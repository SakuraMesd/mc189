//! Корабли (порт полёта из HokaOdyssey/vessels): хранятся по мирам в <папка мира>/ships.json, видны всем игрокам мира.
//! Пилот летит клиентской физикой (поза 20 Гц), сервер только проверяет позу (как VesselMath.check) и рассылает её другим.
//! Корабли v2 (docs/SHIPS-V2.md): корпус и модули (shipmods.rs), владелец и ангар, прочность и щит, урон и уничтожение,
//! метки навигации, выбор цели и короткий варп.
//!
//! Каналы (custom payload, big-endian, строки — как Buf::string):
//!   сервер → клиент "MC189|Ship", первый байт — операция:
//!     1 SHOW   i32 id, string kind, f64 x,y,z, f32 qx,qy,qz,qw, i32 id сущности пилота (−1 — никого)
//!              (он же обновление позы для остальных, пока корабль летит)
//!     2 HIDE   i32 id
//!     3 START  i32 id, f64 x,y,z, f32 qx,qy,qz,qw — ты пилот корабля id
//!     4 END    — ты вышел из корабля (сервер ещё и телепортирует)
//!     5 CORRECT f64 x,y,z, f32 qx,qy,qz,qw — поза отклонена, встать в неё
//!     6 STATS  f32 speed, boost, turn_mul, hull_max, shield_max, warp_charge, warp_cooldown — пилоту после START
//!     7 STATUS f32 hull, f32 shield, f32 warp_left, u8 in_combat — пилоту после START, раз в секунду, после урона
//!     8 WARP_CHARGE f32 секунд   9 WARP_CANCEL string причина
//!     10 WARP_JUMP f64 x,y,z, f32 q×4 — прыжок (встать в позу, скорость 0)
//!     11 MARKS u16 n × (string id, string название, f64 x,y,z, f32 радиус, i32 RGB, u8 вид 0 солнце/1 планета/2 станция/3 корабль)
//!     12 NAV   string id выбранной цели ("" — нет)
//!   клиент → сервер "MC189|ShipC": 1 POSE f64 x,y,z, f32 qx,qy,qz,qw (20 Гц) | 2 BOARD i32 id | 3 EXIT |
//!     4 WARP (начать зарядку; повторно — отменить) | 5 NAV string id ("" — снять)
//! Координаты — МИРОВЫЕ (Y мира, не окна клиента). Кватернион (x,y,z,w) поворачивает вектор системы корабля
//! (нос +Z, верх +Y, левый борт +X) в мировую. Виды — loader/res/mc189_ships.txt (общий с клиентом).
use crate::proto::*;
use crate::shipmods::{self, Effect, Slot};
use crate::world::{World, AIR, MAX_Y, MIN_Y};
use crate::{chat_packet, send, Conn, Shared, SPACE};
use anyhow::Result;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};
use std::time::{Duration, Instant};

const KINDS_TXT: &str = include_str!("../../loader/res/mc189_ships.txt");
/// Дальность посадки (ПКМ по кораблю) и запас сервера на задержку сети.
const BOARD_REACH: f64 = 6.0;
const BOARD_SLACK: f64 = 1.0;
/// Высота глаз игрока над ногами.
const EYE: f64 = 1.62;
/// Тиков без позы до автовыхода (200 тиков = 10 с).
const POSE_TIMEOUT: Duration = Duration::from_secs(10);
const MAX_STRIKES: u32 = 100;
const SAVE_EVERY: Duration = Duration::from_secs(5);
/// «В бою» — урон был меньше 10 с назад (варп запрещён).
const COMBAT: Duration = Duration::from_secs(10);
/// Щит восстанавливается через 5 с после урона.
const REGEN_DELAY: Duration = Duration::from_secs(5);
/// Уничтоженный корабль можно вызвать снова через 60 с.
const RESPAWN_SECS: u64 = 60;
/// Без двигателя: скорость и форсаж.
const BASE_SPEED: f64 = 10.0;
const BASE_BOOST: f64 = 15.0;
/// Радиус взрыва при уничтожении (только картинка, блоки не ломаются).
const BOOM_RADIUS: f32 = 6.0;

#[allow(dead_code)]
pub struct Kind {
    pub name: String,
    pub scale: f64,
    /// место пилота (глаза): система корабля, блоки
    pub seat: [f64; 3],
    /// половины габаритного ящика, блоки
    pub half: [f64; 3],
    pub speed: f64,
    pub boost: f64,
    pub title: String,
}

pub fn kinds() -> &'static Vec<Kind> {
    static K: OnceLock<Vec<Kind>> = OnceLock::new();
    K.get_or_init(|| {
        let nums = |s: &str| -> [f64; 3] {
            let v: Vec<f64> = s.split(',').filter_map(|x| x.trim().parse().ok()).collect();
            [v.first().copied().unwrap_or(0.0), v.get(1).copied().unwrap_or(0.0), v.get(2).copied().unwrap_or(0.0)]
        };
        KINDS_TXT
            .lines()
            .map(str::trim)
            .filter(|l| !l.is_empty() && !l.starts_with('#'))
            .filter_map(|l| {
                let f: Vec<&str> = l.split(';').collect();
                if f.len() < 7 {
                    return None;
                }
                Some(Kind {
                    name: f[0].into(),
                    scale: f[1].parse().ok()?,
                    seat: nums(f[2]),
                    half: nums(f[3]),
                    speed: f[4].parse().ok()?,
                    boost: f[5].parse().ok()?,
                    title: f[6..].join(";"),
                })
            })
            .collect()
    })
}

fn kind_index(name: &str) -> Option<usize> {
    kinds().iter().position(|k| k.name.eq_ignore_ascii_case(name))
}

// ---- корпуса (вид из mc189_ships.txt + характеристики) ----

#[allow(dead_code)]
pub struct Hull {
    pub kind: &'static str,
    /// класс и роль (для /ship info)
    pub class: &'static str,
    pub role: &'static str,
    /// прочность без брони
    pub hull: f64,
    pub slots: &'static [Slot],
    /// стартовый набор модулей (по слотам)
    pub starter: &'static [Option<&'static str>],
}

const HULLS: &[Hull] = &[Hull {
    kind: "corabll",
    class: "корвет",
    role: "боевой",
    hull: 400.0,
    slots: &[Slot::Engine, Slot::Warp, Slot::Defense, Slot::Weapon, Slot::Weapon, Slot::Utility],
    starter: &[Some("engine_1"), Some("warp_1"), Some("shield_1"), Some("laser_1"), None, Some("cargo_1")],
}];

/// Корпус вида (вид без записи в таблице — как первый корпус).
pub fn hull_of(kind: usize) -> &'static Hull {
    let name = kinds().get(kind).map(|k| k.name.as_str()).unwrap_or("");
    HULLS.iter().find(|h| h.kind.eq_ignore_ascii_case(name)).unwrap_or(&HULLS[0])
}

fn starter_mods(kind: usize) -> Vec<Option<String>> {
    let h = hull_of(kind);
    (0..h.slots.len()).map(|i| h.starter.get(i).copied().flatten().map(String::from)).collect()
}

/// Характеристики корабля из корпуса и модулей.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Stats {
    pub speed: f64,
    pub boost: f64,
    pub turn_mul: f64,
    pub hull_max: f64,
    pub shield_max: f64,
    pub shield_regen: f64,
    /// 0 — варпа нет
    pub warp_charge: f64,
    pub warp_cooldown: f64,
}

pub fn stats_for(kind: usize, mods: &[Option<String>]) -> Stats {
    let h = hull_of(kind);
    let mut s = Stats {
        speed: BASE_SPEED,
        boost: BASE_BOOST,
        turn_mul: 1.0,
        hull_max: h.hull,
        shield_max: 0.0,
        shield_regen: 0.0,
        warp_charge: 0.0,
        warp_cooldown: 0.0,
    };
    for (i, m) in mods.iter().enumerate() {
        let Some(m) = m.as_deref().and_then(shipmods::get) else { continue };
        if h.slots.get(i) != Some(&m.slot) {
            continue; // модуль не в своём слоте — не работает
        }
        match m.fx {
            Effect::Engine { speed, boost, turn } => {
                s.speed = speed;
                s.boost = boost;
                s.turn_mul = turn;
            }
            Effect::Warp { charge, cooldown } => {
                s.warp_charge = charge;
                s.warp_cooldown = cooldown;
            }
            Effect::Shield { cap, regen } => {
                s.shield_max += cap;
                s.shield_regen += regen;
            }
            Effect::Armor { hull } => s.hull_max += hull,
            _ => {}
        }
    }
    s
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum State {
    /// стоит в мире — виден, на него садятся
    World,
    /// в ангаре — не виден
    Hangar,
    /// уничтожен (destroyed_at)
    Destroyed,
}

impl State {
    fn id(self) -> &'static str {
        match self {
            State::World => "world",
            State::Hangar => "hangar",
            State::Destroyed => "destroyed",
        }
    }
    fn title(self) -> &'static str {
        match self {
            State::World => "в мире",
            State::Hangar => "в ангаре",
            State::Destroyed => "уничтожен",
        }
    }
}

fn unix_now() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

pub struct Ship {
    pub id: i32,
    kind: usize,
    wid: usize,
    pos: [f64; 3],
    /// (x, y, z, w), единичный
    q: [f64; 4],
    /// eid пилота
    pilot: Option<i32>,
    strikes: u32,
    last_pose: Instant,
    /// ник владельца строчными; None — общий (корабль оператора)
    owner: Option<String>,
    state: State,
    destroyed_at: u64,
    hull: f64,
    shield: f64,
    /// по слотам корпуса: id модуля или None
    mods: Vec<Option<String>>,
    /// момент последнего урона (не сохраняется)
    last_damage: Option<Instant>,
    /// идёт зарядка варпа с этого момента
    warp_charge: Option<Instant>,
    /// варп снова готов с этого момента
    warp_ready: Option<Instant>,
}

impl Ship {
    fn new(id: i32, kind: usize, wid: usize, pos: [f64; 3], q: [f64; 4], owner: Option<String>, state: State) -> Ship {
        let mods = starter_mods(kind);
        let st = stats_for(kind, &mods);
        Ship {
            id,
            kind,
            wid,
            pos,
            q,
            pilot: None,
            strikes: 0,
            last_pose: Instant::now(),
            owner,
            state,
            destroyed_at: 0,
            hull: st.hull_max,
            shield: st.shield_max,
            mods,
            last_damage: None,
            warp_charge: None,
            warp_ready: None,
        }
    }

    fn stats(&self) -> Stats {
        stats_for(self.kind, &self.mods)
    }

    fn in_combat(&self) -> bool {
        self.last_damage.is_some_and(|t| t.elapsed() < COMBAT)
    }

    /// Секунд до готовности варпа (0 — готов).
    fn warp_left(&self) -> f64 {
        self.warp_ready.map_or(0.0, |t| t.saturating_duration_since(Instant::now()).as_secs_f64())
    }

    fn owned_by(&self, name: &str) -> bool {
        self.owner.as_deref() == Some(name.to_lowercase().as_str())
    }

    /// Прочность и щит не больше максимума (после смены модулей).
    fn clamp(&mut self) {
        let st = self.stats();
        self.hull = self.hull.min(st.hull_max);
        self.shield = self.shield.min(st.shield_max);
    }
}

pub struct Ships {
    list: Vec<Ship>,
    next: i32,
    dirs: Vec<PathBuf>,
    /// куда телепортировать вышедшего пилота при ближайшем пакете от него: eid → (x, y, z)
    pub pending_tp: HashMap<i32, (f64, f64, f64)>,
    /// выбранная цель навигации: eid → id метки
    pub nav: HashMap<i32, String>,
    last_save: Instant,
    /// щит восстановился — записать при ближайшем сохранении
    dirty: bool,
}

impl Ships {
    pub fn load(dirs: Vec<PathBuf>) -> Self {
        let mut s = Ships { list: Vec::new(), next: 1, dirs, pending_tp: HashMap::new(), nav: HashMap::new(), last_save: Instant::now(), dirty: false };
        for wid in 0..s.dirs.len() {
            let path = s.dirs[wid].join("ships.json");
            let Some(v) = std::fs::read(&path).ok().and_then(|b| serde_json::from_slice::<Value>(&b).ok()) else { continue };
            s.next = s.next.max(v["next"].as_i64().unwrap_or(1) as i32);
            for e in v["ships"].as_array().cloned().unwrap_or_default() {
                let (Some(id), Some(k)) = (e["id"].as_i64(), e["kind"].as_str().and_then(kind_index)) else { continue };
                let f = |a: &Value, i: usize| a[i].as_f64().unwrap_or(0.0);
                let q = [f(&e["q"], 0), f(&e["q"], 1), f(&e["q"], 2), f(&e["q"], 3)];
                let q = normalize(q).unwrap_or([0.0, 0.0, 0.0, 1.0]);
                s.next = s.next.max(id as i32 + 1);
                let pos = [e["x"].as_f64().unwrap_or(0.0), e["y"].as_f64().unwrap_or(0.0), e["z"].as_f64().unwrap_or(0.0)];
                // поля v2: нет поля (файл v1) — значение по умолчанию
                let owner = e["owner"].as_str().map(str::to_lowercase).filter(|o| !o.is_empty());
                let state = match e["state"].as_str() {
                    Some("hangar") => State::Hangar,
                    Some("destroyed") => State::Destroyed,
                    _ => State::World,
                };
                let mut sh = Ship::new(id as i32, k, wid, pos, q, owner, state);
                if let Some(a) = e["mods"].as_array() {
                    let n = hull_of(k).slots.len();
                    sh.mods = (0..n).map(|i| a.get(i).and_then(|m| m.as_str()).filter(|m| shipmods::get(m).is_some()).map(String::from)).collect();
                }
                let st = sh.stats();
                sh.hull = e["hull"].as_f64().filter(|h| h.is_finite()).unwrap_or(st.hull_max).min(st.hull_max);
                sh.shield = e["shield"].as_f64().filter(|h| h.is_finite()).unwrap_or(st.shield_max).clamp(0.0, st.shield_max);
                sh.destroyed_at = e["destroyed_at"].as_u64().unwrap_or(0);
                s.list.push(sh);
            }
        }
        if !s.list.is_empty() {
            println!("кораблей загружено: {}", s.list.len());
        }
        s
    }

    /// Записать мир wid (атомарно: временный файл + rename).
    fn save_world(&self, wid: usize) {
        let Some(dir) = self.dirs.get(wid) else { return };
        let ships: Vec<Value> = self
            .list
            .iter()
            .filter(|s| s.wid == wid)
            .map(|s| {
                json!({"id": s.id, "kind": kinds()[s.kind].name, "x": s.pos[0], "y": s.pos[1], "z": s.pos[2], "q": s.q,
                    "owner": s.owner, "state": s.state.id(), "destroyed_at": s.destroyed_at, "hull": s.hull, "shield": s.shield,
                    "mods": s.mods})
            })
            .collect();
        let v = json!({"next": self.next, "ships": ships});
        let _ = std::fs::create_dir_all(dir);
        let path = dir.join("ships.json");
        let tmp = dir.join("ships.json.tmp");
        if std::fs::write(&tmp, serde_json::to_vec_pretty(&v).unwrap()).is_ok() {
            let _ = std::fs::rename(&tmp, &path);
        }
    }

    pub fn save_all(&self) {
        for wid in 0..self.dirs.len() {
            self.save_world(wid);
        }
    }

    fn get(&self, id: i32) -> Option<&Ship> {
        self.list.iter().find(|s| s.id == id)
    }

    fn get_mut(&mut self, id: i32) -> Option<&mut Ship> {
        self.list.iter_mut().find(|s| s.id == id)
    }

    fn take_id(&mut self) -> i32 {
        let id = self.next;
        self.next += 1;
        id
    }
}

// ---- метки навигации ----

pub struct Mark {
    pub id: String,
    pub name: String,
    pub pos: [f64; 3],
    pub r: f64,
    pub rgb: u32,
    /// 0 солнце, 1 планета, 2 станция, 3 корабль
    pub kind: u8,
}

/// Названия планет по типу (порядок KINDS в space.rs).
const PLANET_NAMES: [&str; 10] = ["Зелёная", "Пустынная", "Марс", "Ледяная", "Грибная", "Океан", "Вулканическая", "Энд", "Газовый гигант", "Кварцевая"];

/// Метки игрока name в мире wid: солнце, планеты, станция-хаб, свои корабли в мире. Только в мире космоса.
fn marks_for(st: &Ships, name: &str, wid: usize) -> Vec<Mark> {
    let mut v = Vec::new();
    if wid != SPACE {
        return v;
    }
    let mut planet = 0;
    for b in crate::space::bodies() {
        let pos = [b.x as f64, b.y as f64, b.z as f64];
        if b.kind == 0 {
            v.push(Mark { id: "sun".into(), name: "Солнце".into(), pos, r: b.r as f64, rgb: b.rgb_a, kind: 0 });
        } else {
            let n = PLANET_NAMES.get(planet).copied().unwrap_or("Планета");
            v.push(Mark { id: format!("planet{planet}"), name: n.into(), pos, r: b.r as f64, rgb: b.rgb_a, kind: 1 });
            planet += 1;
        }
    }
    let h = crate::hub();
    if h.0 == SPACE {
        v.push(Mark { id: "hub".into(), name: "Станция-хаб".into(), pos: [h.1, h.2, h.3], r: 0.0, rgb: 0x55FFFF, kind: 2 });
    }
    for s in st.list.iter().filter(|s| s.wid == wid && s.state == State::World && s.owned_by(name)) {
        v.push(Mark { id: format!("ship{}", s.id), name: format!("Мой корабль {}", s.id), pos: s.pos, r: 0.0, rgb: 0x55FF55, kind: 3 });
    }
    v
}

/// Найти метку по id, номеру (с 1) или названию (без учёта регистра; сначала точное, потом начало).
fn find_mark<'a>(marks: &'a [Mark], q: &str) -> Option<&'a Mark> {
    let ql = q.to_lowercase();
    if let Some(m) = marks.iter().find(|m| m.id.eq_ignore_ascii_case(q)) {
        return Some(m);
    }
    if let Ok(n) = q.parse::<usize>() {
        return marks.get(n.wrapping_sub(1));
    }
    marks
        .iter()
        .find(|m| m.name.to_lowercase() == ql)
        .or_else(|| marks.iter().find(|m| m.name.to_lowercase().starts_with(&ql)))
}

/// Отступ точки прибытия варпа от центра цели.
fn warp_offset(m: &Mark) -> f64 {
    match m.kind {
        0 => m.r + 1500.0,
        1 => m.r + 400.0,
        _ => 80.0,
    }
}

/// Точка прибытия варпа: центр цели + направление (от цели к кораблю) × отступ; нос — на цель.
fn warp_dest(from: [f64; 3], m: &Mark) -> ([f64; 3], [f64; 4]) {
    let d = [from[0] - m.pos[0], from[1] - m.pos[1], from[2] - m.pos[2]];
    let n = (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt();
    let dir = if n > 1e-6 { [d[0] / n, d[1] / n, d[2] / n] } else { [1.0, 0.0, 0.0] };
    let off = warp_offset(m);
    let mut p = [m.pos[0] + dir[0] * off, m.pos[1] + dir[1] * off, m.pos[2] + dir[2] * off];
    p[1] = p[1].clamp(MIN_Y as f64 + 16.0, MAX_Y as f64 - 16.0);
    (p, look_q([-dir[0], -dir[1], -dir[2]]))
}

// ---- кватернионы (x, y, z, w) ----

fn normalize(q: [f64; 4]) -> Option<[f64; 4]> {
    let n = (q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]).sqrt();
    if n.is_finite() && n > 1e-9 {
        Some([q[0] / n, q[1] / n, q[2] / n, q[3] / n])
    } else {
        None
    }
}

fn rot(q: [f64; 4], v: [f64; 3]) -> [f64; 3] {
    let u = [q[0], q[1], q[2]];
    let w = q[3];
    let cross = |a: [f64; 3], b: [f64; 3]| [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]];
    let t = cross(u, v);
    let t = [2.0 * t[0], 2.0 * t[1], 2.0 * t[2]];
    let c = cross(u, t);
    [v[0] + w * t[0] + c[0], v[1] + w * t[1] + c[1], v[2] + w * t[2] + c[2]]
}

fn conj(q: [f64; 4]) -> [f64; 4] {
    [-q[0], -q[1], -q[2], q[3]]
}

fn qmul(a: [f64; 4], b: [f64; 4]) -> [f64; 4] {
    [
        a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
        a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
        a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
        a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
    ]
}

/// Поворот без крена, уводящий нос (+Z) в направление f (единичное): курс вокруг Y, затем тангаж вокруг X.
fn look_q(f: [f64; 3]) -> [f64; 4] {
    let yaw = f[0].atan2(f[2]);
    let pitch = -f[1].clamp(-1.0, 1.0).asin();
    let qy = [0.0, (yaw / 2.0).sin(), 0.0, (yaw / 2.0).cos()];
    let qx = [(pitch / 2.0).sin(), 0.0, 0.0, (pitch / 2.0).cos()];
    qmul(qy, qx)
}

/// Угол между двумя поворотами, градусы.
fn angle_between(a: [f64; 4], b: [f64; 4]) -> f64 {
    let d = (a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]).abs().min(1.0);
    2.0 * d.acos().to_degrees()
}

/// Расстояние от точки до ориентированной коробки корабля (0 — внутри).
fn dist_to_box(s: &Ship, p: [f64; 3]) -> f64 {
    let h = kinds()[s.kind].half;
    let l = rot(conj(s.q), [p[0] - s.pos[0], p[1] - s.pos[1], p[2] - s.pos[2]]);
    let d = [(l[0].abs() - h[0]).max(0.0), (l[1].abs() - h[1]).max(0.0), (l[2].abs() - h[2]).max(0.0)];
    (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt()
}

// ---- пакеты ----

fn ship_pkt(op: u8) -> Buf {
    let mut b = Buf::packet(0x3F);
    b.string("MC189|Ship").u8(op);
    b
}

fn show_msg(s: &Ship) -> Vec<u8> {
    let mut b = ship_pkt(1);
    b.i32(s.id).string(&kinds()[s.kind].name);
    b.f64(s.pos[0]).f64(s.pos[1]).f64(s.pos[2]);
    b.f32(s.q[0] as f32).f32(s.q[1] as f32).f32(s.q[2] as f32).f32(s.q[3] as f32);
    b.i32(s.pilot.unwrap_or(-1));
    b.take()
}

fn hide_msg(id: i32) -> Vec<u8> {
    ship_pkt(2).i32(id).take()
}

fn pose_msg(op: u8, id: Option<i32>, s: &Ship) -> Vec<u8> {
    let mut b = ship_pkt(op);
    if let Some(id) = id {
        b.i32(id);
    }
    b.f64(s.pos[0]).f64(s.pos[1]).f64(s.pos[2]);
    b.f32(s.q[0] as f32).f32(s.q[1] as f32).f32(s.q[2] as f32).f32(s.q[3] as f32);
    b.take()
}

fn stats_msg(st: &Stats) -> Vec<u8> {
    let mut b = ship_pkt(6);
    for v in [st.speed, st.boost, st.turn_mul, st.hull_max, st.shield_max, st.warp_charge, st.warp_cooldown] {
        b.f32(v as f32);
    }
    b.take()
}

fn status_msg(s: &Ship) -> Vec<u8> {
    ship_pkt(7).f32(s.hull.max(0.0) as f32).f32(s.shield.max(0.0) as f32).f32(s.warp_left() as f32).u8(s.in_combat() as u8).take()
}

fn warp_charge_msg(secs: f64) -> Vec<u8> {
    ship_pkt(8).f32(secs as f32).take()
}

fn warp_cancel_msg(why: &str) -> Vec<u8> {
    ship_pkt(9).string(why).take()
}

fn marks_msg(marks: &[Mark]) -> Vec<u8> {
    let mut b = ship_pkt(11);
    b.u16(marks.len() as u16);
    for m in marks {
        b.string(&m.id).string(&m.name).f64(m.pos[0]).f64(m.pos[1]).f64(m.pos[2]).f32(m.r as f32).i32(m.rgb as i32).u8(m.kind);
    }
    b.take()
}

fn nav_msg(id: &str) -> Vec<u8> {
    ship_pkt(12).string(id).take()
}

/// 0x27 Explosion: x, y (клиентский), z, радиус, 0 блоков, скорость 0.
fn explosion_msg(x: f64, cy: f64, z: f64) -> Vec<u8> {
    Buf::packet(0x27).f32(x as f32).f32(cy as f32).f32(z as f32).f32(BOOM_RADIUS).i32(0).f32(0.0).f32(0.0).f32(0.0).take()
}

/// Мировая точка глаз пилота.
fn seat_world(s: &Ship) -> [f64; 3] {
    let seat = kinds()[s.kind].seat;
    let r = rot(s.q, seat);
    [s.pos[0] + r[0], s.pos[1] + r[1], s.pos[2] + r[2]]
}

/// Свободное место для вышедшего пилота рядом с кораблём: под ногами не воздух, 2 блока воздуха над.
/// Перебор — от ближних к дальним: борта, корма, нос, диагонали. Нет места — рядом с бортом в воздухе.
fn exit_spot(w: &World, s: &Ship) -> (f64, f64, f64) {
    let h = kinds()[s.kind].half;
    let right = rot(s.q, [1.0, 0.0, 0.0]);
    let fwd = rot(s.q, [0.0, 0.0, 1.0]);
    let hz = |v: [f64; 3]| {
        let n = (v[0] * v[0] + v[2] * v[2]).sqrt();
        if n < 0.3 { None } else { Some([v[0] / n, v[2] / n]) }
    };
    let mut dirs: Vec<([f64; 2], f64)> = Vec::new(); // направление, расстояние до коробки в этом направлении
    if let Some(d) = hz(right) {
        dirs.push((d, h[0]));
        dirs.push(([-d[0], -d[1]], h[0]));
    }
    if let Some(d) = hz(fwd) {
        dirs.push((d, h[2]));
        dirs.push(([-d[0], -d[1]], h[2]));
    }
    let hmax = h[0].max(h[2]);
    for i in 0..8 {
        let a = i as f64 * std::f64::consts::FRAC_PI_4;
        dirs.push(([a.cos(), a.sin()], hmax));
    }
    let mut cands: Vec<(f64, i32, i32)> = Vec::new();
    for extra in [1.5, 2.5, 3.5, 5.0] {
        for (d, base) in &dirs {
            let (x, z) = (s.pos[0] + d[0] * (base + extra), s.pos[2] + d[1] * (base + extra));
            cands.push((extra, x.floor() as i32, z.floor() as i32));
        }
    }
    let top = (s.pos[1] + h[1].max(h[0]) + 3.0).floor() as i32;
    let bot = (s.pos[1] - h[1].max(h[0]) - 12.0).floor() as i32;
    for (_, bx, bz) in cands {
        for y in (bot..=top).rev() {
            if w.get(bx, y - 1, bz) != AIR && w.get(bx, y, bz) == AIR && w.get(bx, y + 1, bz) == AIR {
                return (bx as f64 + 0.5, y as f64, bz as f64 + 0.5);
            }
        }
    }
    let side = h[0] + 1.5;
    (s.pos[0] + right[0] * side, s.pos[1] - h[1], s.pos[2] + right[2] * side)
}

/// Право на подкоманду /ship (проверяет main.rs): вызов, уборка, свои корабли — всем;
/// spawn/remove/tp — «ship»; урон, модули, выдача, список всех — «ship.admin».
pub fn ship_perm(args: &[&str]) -> Option<&'static str> {
    match args.first().copied().unwrap_or("") {
        "call" | "store" | "info" => None,
        "list" if args.get(1).copied() != Some("all") => None,
        "list" | "hurt" | "fit" | "give" => Some("ship.admin"),
        _ => Some("ship"),
    }
}

impl Shared {
    /// Пилот eid выходит из корабля (если летел): END ему, остальным — SHOW без пилота, сохранить.
    /// teleport — поставить его рядом с кораблём (при ближайшем пакете от него, Conn::ship_tick).
    pub fn ship_release(&self, eid: i32, why: &str, teleport: bool) {
        let (wid, msg, charging, owner) = {
            let mut st = self.ships.lock().unwrap();
            let Some(i) = st.list.iter().position(|s| s.pilot == Some(eid)) else { return };
            let owner = st.list[i].owner.clone();
            st.list[i].pilot = None;
            st.list[i].strikes = 0;
            let charging = st.list[i].warp_charge.take().is_some(); // выход — зарядка варпа сорвана
            if teleport {
                let spot = exit_spot(&self.worlds[st.list[i].wid].lock().unwrap(), &st.list[i]);
                st.pending_tp.insert(eid, spot);
            }
            let wid = st.list[i].wid;
            let msg = show_msg(&st.list[i]);
            st.save_world(wid);
            (wid, msg, charging, owner)
        };
        let ps = self.players.lock().unwrap();
        if let Some(p) = ps.get(&eid) {
            if charging {
                send(&p.tx, warp_cancel_msg("Выход из корабля"));
            }
            send(&p.tx, ship_pkt(4).take());
            if !why.is_empty() {
                send(&p.tx, chat_packet(&chat_json(why), 0));
            }
        }
        drop(ps);
        self.broadcast_world(wid, msg, Some(eid));
        // корабль встал на новом месте — метка «Мой корабль» у владельца туда же
        if let Some(o) = owner {
            self.send_marks_to(&o);
        }
    }

    /// Метки игрока name (если онлайн) — заново (вызов/уборка/уничтожение его корабля).
    pub fn send_marks_to(&self, name: &str) {
        let who = self.players.lock().unwrap().values().find(|p| p.name.eq_ignore_ascii_case(name)).map(|p| (p.wid, p.tx.clone()));
        let Some((wid, tx)) = who else { return };
        let msg = marks_msg(&marks_for(&self.ships.lock().unwrap(), name, wid));
        send(&tx, msg);
    }

    /// Стартовый корабль: у игрока нет ни одного — выдать corabll в ангар (мир wid). Some(id) — выдан.
    pub fn ship_starter(&self, name: &str, wid: usize) -> Option<i32> {
        let mut st = self.ships.lock().unwrap();
        if st.list.iter().any(|s| s.owned_by(name)) {
            return None;
        }
        let k = kind_index("corabll").unwrap_or(0);
        let id = st.take_id();
        st.list.push(Ship::new(id, k, wid, [0.0; 3], [0.0, 0.0, 0.0, 1.0], Some(name.to_lowercase()), State::Hangar));
        st.save_world(wid);
        println!("{name}: выдан стартовый корабль {id}");
        Some(id)
    }

    /// Урон кораблю id: сначала щит, остаток — прочность. Прочность ≤ 0 — уничтожение.
    /// Some((прочность, щит, уничтожен)); None — корабля нет в мире.
    pub fn ship_damage(&self, id: i32, amount: f64) -> Option<(f64, f64, bool)> {
        let amount = amount.max(0.0);
        let (pilot, msgs, dead) = {
            let mut st = self.ships.lock().unwrap();
            let s = st.get_mut(id).filter(|s| s.state == State::World)?;
            let absorb = s.shield.min(amount);
            s.shield -= absorb;
            s.hull -= amount - absorb;
            s.last_damage = Some(Instant::now());
            let mut msgs = Vec::new();
            if s.warp_charge.take().is_some() {
                msgs.push(warp_cancel_msg("Урон — варп сорван"));
            }
            let dead = s.hull <= 0.0;
            if dead {
                s.hull = 0.0;
            }
            msgs.push(status_msg(s));
            let pilot = s.pilot;
            let dead = dead.then(|| (s.wid, s.pos, s.owner.clone()));
            st.dirty = true;
            (pilot, msgs, dead)
        };
        if let Some(pe) = pilot {
            if let Some(p) = self.players.lock().unwrap().get(&pe) {
                for m in msgs {
                    send(&p.tx, m);
                }
            }
        }
        let Some((wid, pos, owner)) = dead else {
            let st = self.ships.lock().unwrap();
            let s = st.get(id)?;
            return Some((s.hull, s.shield, false));
        };
        // уничтожение: взрыв каждому зрителю мира (Y — в его окне), пилот выходит, корабль прячется
        self.broadcast_with(None, |p| if p.wid == wid { Some(explosion_msg(pos[0], pos[1] - p.wy as f64, pos[2])) } else { None });
        if let Some(pe) = pilot {
            self.ship_release(pe, "", true);
        }
        {
            let mut st = self.ships.lock().unwrap();
            if let Some(s) = st.get_mut(id) {
                s.state = State::Destroyed;
                s.destroyed_at = unix_now();
                s.hull = 0.0;
                s.shield = 0.0;
                s.pilot = None;
                s.warp_charge = None;
            }
            st.save_world(wid);
        }
        self.broadcast_world(wid, hide_msg(id), None);
        println!("корабль {id} уничтожен");
        if let Some(o) = owner {
            self.tell(&o, "§cКорабль уничтожен. Вызвать снова — через 60 с");
            self.send_marks_to(&o);
        }
        Some((0.0, 0.0, true))
    }
}

/// Фоновая проверка (раз в секунду): нет позы 200 тиков — автовыход; восстановление щитов; STATUS пилотам;
/// пока кто-то летит (или щиты менялись) — сохранение раз в 5 с.
pub fn spawn_ticker(sh: Arc<Shared>) {
    tokio::spawn(async move {
        let mut t = tokio::time::interval(Duration::from_secs(1));
        loop {
            t.tick().await;
            let (stale, status) = {
                let mut st = sh.ships.lock().unwrap();
                let stale: Vec<i32> = st.list.iter().filter(|s| s.pilot.is_some() && s.last_pose.elapsed() > POSE_TIMEOUT).filter_map(|s| s.pilot).collect();
                let mut regen = false;
                for s in st.list.iter_mut().filter(|s| s.state != State::Destroyed) {
                    let sts = s.stats();
                    if s.shield < sts.shield_max && s.last_damage.map_or(true, |t| t.elapsed() >= REGEN_DELAY) {
                        s.shield = (s.shield + sts.shield_regen).min(sts.shield_max);
                        regen = true;
                    }
                }
                st.dirty |= regen;
                let status: Vec<(i32, Vec<u8>)> = st.list.iter().filter_map(|s| s.pilot.map(|p| (p, status_msg(s)))).collect();
                let flying = !status.is_empty();
                if (flying || st.dirty) && st.last_save.elapsed() >= SAVE_EVERY {
                    st.last_save = Instant::now();
                    st.dirty = false;
                    st.save_all();
                }
                (stale, status)
            };
            if !status.is_empty() {
                let ps = sh.players.lock().unwrap();
                for (eid, m) in status {
                    if let Some(p) = ps.get(&eid) {
                        send(&p.tx, m);
                    }
                }
            }
            for eid in stale {
                sh.ship_release(eid, "§eНет связи с кораблём — автовыход", true);
            }
        }
    });
}

enum Pose {
    Ok { wid: usize, show: Vec<u8>, feet: (f64, f64, f64) },
    Bad(Vec<u8>),
    Ignore,
    Kick,
}

/// Итог проверки зарядки варпа (Conn::ship_tick).
enum Warp {
    Wait,
    Cancel(&'static str),
    Jump { wid: usize, jump: Vec<u8>, show: Vec<u8>, feet: (f64, f64, f64), yaw: f32, pitch: f32 },
}

impl Conn {
    fn is_op(&self) -> bool {
        self.sh.perms.lock().unwrap().is_op(&self.name)
    }

    /// Корабли мира → мне (вход, смена мира); old — мир, чьи корабли надо спрятать.
    pub fn ship_sync(&self, old: Option<usize>) {
        let st = self.sh.ships.lock().unwrap();
        for s in &st.list {
            if Some(s.wid) == old && s.wid != self.wid {
                self.send(hide_msg(s.id));
            }
        }
        for s in &st.list {
            if s.wid == self.wid && s.state == State::World {
                self.send(show_msg(s));
            }
        }
    }

    /// Метки навигации мне (вход, смена мира).
    pub fn send_marks(&self) {
        let msg = marks_msg(&marks_for(&self.sh.ships.lock().unwrap(), &self.name, self.wid));
        self.send(msg);
    }

    /// После каждого пакета: если пилота вывели (таймаут, удаление корабля, провалы проверок) — телепорт к кораблю;
    /// если зарядка варпа закончилась — прыжок.
    pub fn ship_tick(&mut self) {
        if self.ship.is_none() {
            return;
        }
        let (still, tp, warp) = {
            let mut st = self.sh.ships.lock().unwrap();
            let still = st.list.iter().any(|s| s.pilot == Some(self.eid));
            let tp = st.pending_tp.remove(&self.eid);
            let warp = if still { self.warp_due(&mut st) } else { Warp::Wait };
            (still, tp, warp)
        };
        if !still {
            self.ship = None;
        }
        if let Some((x, y, z)) = tp {
            let yaw = self.sh.players.lock().unwrap().get(&self.eid).map(|p| p.yaw).unwrap_or(0.0);
            self.teleport_world(x, y, z, yaw, 0.0);
        }
        match warp {
            Warp::Wait => {}
            Warp::Cancel(why) => self.send(warp_cancel_msg(why)),
            Warp::Jump { wid, jump, show, feet, yaw, pitch } => {
                self.send(jump);
                self.sh.broadcast_world(wid, show, Some(self.eid));
                // игрок — на место пилота, окно и столбцы — заново
                self.teleport_world_ex(feet.0, feet.1, feet.2, yaw, pitch, true);
                self.msg("§bВарп-прыжок");
            }
        }
    }

    /// Зарядка варпа моего корабля закончилась? Тогда перенос корабля к цели (под замком кораблей).
    fn warp_due(&self, st: &mut Ships) -> Warp {
        let Some(i) = st.list.iter().position(|s| s.pilot == Some(self.eid)) else { return Warp::Wait };
        let Some(t0) = st.list[i].warp_charge else { return Warp::Wait };
        let sts = st.list[i].stats();
        if t0.elapsed().as_secs_f64() < sts.warp_charge {
            return Warp::Wait;
        }
        st.list[i].warp_charge = None;
        let target = st.nav.get(&self.eid).cloned().unwrap_or_default();
        let marks = marks_for(st, &self.name, st.list[i].wid);
        let own = format!("ship{}", st.list[i].id);
        let Some(m) = marks.iter().find(|m| m.id == target && m.id != own) else { return Warp::Cancel("Цель пропала") };
        let (dest, q) = warp_dest(st.list[i].pos, m);
        let s = &mut st.list[i];
        s.pos = dest;
        s.q = q;
        s.last_pose = Instant::now();
        s.strikes = 0;
        s.warp_ready = Some(Instant::now() + Duration::from_secs_f64(sts.warp_cooldown));
        let sw = seat_world(s);
        let f = rot(q, [0.0, 0.0, 1.0]);
        let yaw = (-f[0]).atan2(f[2]).to_degrees() as f32;
        let pitch = (-f[1].clamp(-1.0, 1.0).asin()).to_degrees() as f32;
        let w = Warp::Jump { wid: s.wid, jump: pose_msg(10, None, s), show: show_msg(s), feet: (sw[0], sw[1] - EYE, sw[2]), yaw, pitch };
        let wid = s.wid;
        println!("{}: варп корабля {} к {} ({:.0} {:.0} {:.0})", self.name, s.id, m.id, dest[0], dest[1], dest[2]);
        st.save_world(wid);
        w
    }

    /// Выйти без телепорта (смена мира, телепорт командой, отключение).
    pub fn ship_drop(&mut self) {
        if self.ship.take().is_some() {
            self.sh.ship_release(self.eid, "", false);
            self.sh.ships.lock().unwrap().pending_tp.remove(&self.eid);
        }
    }

    /// MC189|ShipC от клиента.
    pub fn on_ship_packet(&mut self, d: &[u8]) -> Result<()> {
        let mut r = Reader::new(d);
        match r.u8()? {
            1 => {
                let p = [r.f64()?, r.f64()?, r.f64()?];
                let q = [r.f32()? as f64, r.f32()? as f64, r.f32()? as f64, r.f32()? as f64];
                self.ship_pose(p, q);
            }
            2 => {
                let id = r.i32()?;
                self.ship_board(id);
            }
            3 => {
                if self.ship.is_some() {
                    self.sh.ship_release(self.eid, "", true);
                    self.ship_tick();
                }
            }
            4 => self.ship_warp(),
            5 => {
                let id = r.string(64)?;
                self.set_nav(&id, false);
            }
            _ => {}
        }
        Ok(())
    }

    /// Выбрать цель навигации (id, номер или название; "" — снять). Ответ — NAV (и сообщение, если chat).
    fn set_nav(&mut self, q: &str, chat: bool) {
        let q = q.trim();
        let found = if q.is_empty() || q == "-" || q.eq_ignore_ascii_case("none") || q.eq_ignore_ascii_case("off") {
            Some(None)
        } else {
            let st = self.sh.ships.lock().unwrap();
            find_mark(&marks_for(&st, &self.name, self.wid), q).map(|m| Some((m.id.clone(), m.name.clone())))
        };
        let cur = {
            let mut st = self.sh.ships.lock().unwrap();
            match &found {
                Some(Some((id, _))) => {
                    st.nav.insert(self.eid, id.clone());
                }
                Some(None) => {
                    st.nav.remove(&self.eid);
                }
                None => {}
            }
            st.nav.get(&self.eid).cloned().unwrap_or_default()
        };
        self.send(nav_msg(&cur));
        if chat {
            match found {
                Some(Some((_, name))) => self.msg(&format!("§aЦель: {name}")),
                Some(None) => self.msg("§7Цель снята"),
                None => self.msg("§cНет такой цели. /nav — список"),
            }
        }
    }

    /// /nav [цель] — без аргумента список меток.
    pub fn nav_command(&mut self, args: &[&str]) {
        if args.is_empty() {
            let (marks, cur) = {
                let st = self.sh.ships.lock().unwrap();
                (marks_for(&st, &self.name, self.wid), st.nav.get(&self.eid).cloned().unwrap_or_default())
            };
            if marks.is_empty() {
                return self.msg("§7Меток нет (навигация — только в космосе)");
            }
            let (x, y, z) = self.cur_pos();
            self.msg("§7Цели (/nav <номер|id|название>, /nav - — снять):");
            for (i, m) in marks.iter().enumerate() {
                let d = ((m.pos[0] - x).powi(2) + (m.pos[1] - y).powi(2) + (m.pos[2] - z).powi(2)).sqrt();
                let sel = if m.id == cur { "§e" } else { "§7" };
                self.msg(&format!("{sel}{} {} ({}) — {:.1} км", i + 1, m.name, m.id, d / 1000.0));
            }
            return;
        }
        self.set_nav(&args.join(" "), true);
    }

    /// WARP от клиента: начать зарядку короткого варпа к цели (если уже заряжается — отменить).
    fn ship_warp(&mut self) {
        let Some(id) = self.ship else { return self.send(warp_cancel_msg("Ты не в корабле")) };
        let res: Result<f64, String> = {
            let mut st = self.sh.ships.lock().unwrap();
            let target = st.nav.get(&self.eid).cloned().unwrap_or_default();
            let marks = marks_for(&st, &self.name, self.wid);
            match st.get_mut(id).filter(|s| s.pilot == Some(self.eid)) {
                None => Err("Ты не в корабле".into()),
                Some(s) if s.warp_charge.is_some() => {
                    s.warp_charge = None;
                    Err("Варп отменён".into())
                }
                Some(s) => {
                    let sts = s.stats();
                    if sts.warp_charge <= 0.0 {
                        Err("Нет варп-привода".into())
                    } else if s.wid != SPACE {
                        Err("Варп — только в космосе".into())
                    } else if s.in_combat() {
                        Err("В бою варп недоступен".into())
                    } else if s.warp_left() > 0.0 {
                        Err(format!("Перезарядка, ещё {:.0} с", s.warp_left().ceil()))
                    } else if !marks.iter().any(|m| m.id == target && m.id != format!("ship{}", s.id)) {
                        Err("Нет цели (N — выбрать)".into())
                    } else {
                        s.warp_charge = Some(Instant::now());
                        Ok(sts.warp_charge)
                    }
                }
            }
        };
        match res {
            Ok(secs) => self.send(warp_charge_msg(secs)),
            Err(why) => self.send(warp_cancel_msg(&why)),
        }
    }

    fn ship_board(&mut self, id: i32) {
        if self.ship.is_some() {
            return;
        }
        let (px, py, pz) = self.cur_pos();
        let eye = [px, py + EYE, pz];
        let gm = self.gamemode;
        let op = self.is_op();
        let me = self.name.to_lowercase();
        let res: Result<(Vec<u8>, Vec<u8>, Vec<u8>), &str> = {
            let mut st = self.sh.ships.lock().unwrap();
            let wid = self.wid;
            match st.list.iter_mut().find(|s| s.id == id) {
                None => Err("§cКорабля нет"),
                Some(s) if s.state != State::World => Err("§cКорабля нет"),
                Some(s) if s.wid != wid => Err("§cКорабль в другом мире"),
                Some(s) if s.pilot.is_some() => Err("§cКорабль занят"),
                Some(s) if !op && s.owner.as_ref().is_some_and(|o| *o != me) => Err("§cЭто чужой корабль"),
                Some(_) if gm == 3 => Err("§cНаблюдателю нельзя"),
                Some(s) if dist_to_box(s, eye) > BOARD_REACH + BOARD_SLACK => Err("§cСлишком далеко"),
                Some(s) => {
                    s.pilot = Some(self.eid);
                    s.strikes = 0;
                    s.last_pose = Instant::now();
                    s.warp_charge = None;
                    Ok((pose_msg(3, Some(s.id), s), stats_msg(&s.stats()), status_msg(s)))
                }
            }
        };
        match res {
            Err(m) => self.msg(m),
            Ok((start, stats, status)) => {
                self.ship = Some(id);
                self.send(start);
                self.send(stats);
                self.send(status);
                let (show, wid) = {
                    let st = self.sh.ships.lock().unwrap();
                    let s = st.get(id).unwrap();
                    (show_msg(s), s.wid)
                };
                self.sh.broadcast_world(wid, show, Some(self.eid));
            }
        }
    }

    /// POSE: проверки как VesselMath.check; принятая поза — в корабль, игрока на место пилота, остальным SHOW.
    fn ship_pose(&mut self, p: [f64; 3], q: [f64; 4]) {
        let Some(id) = self.ship else { return };
        let eid = self.eid;
        let verdict = {
            let mut st = self.sh.ships.lock().unwrap();
            match st.list.iter_mut().find(|s| s.id == id && s.pilot == Some(eid)) {
                None => Pose::Ignore,
                Some(s) => {
                    let el = s.last_pose.elapsed();
                    if el < Duration::from_millis(25) {
                        Pose::Ignore // чаще 40 Гц — отбрасываем (иначе поток поз обходит лимит скорости)
                    } else {
                        let dt = (el.as_secs_f64() * 20.0).clamp(1.0, 40.0);
                        let boost = s.stats().boost; // форсаж — из двигателя (Stats), не из таблицы видов
                        let nq = normalize(q);
                        let qlen = (q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]).sqrt();
                        let dist = ((p[0] - s.pos[0]).powi(2) + (p[1] - s.pos[1]).powi(2) + (p[2] - s.pos[2]).powi(2)).sqrt();
                        let ok = p.iter().all(|v| v.is_finite() && v.abs() < 3.0e7)
                            && q.iter().all(|v| v.is_finite())
                            && (0.5..=1.5).contains(&qlen)
                            && (MIN_Y as f64..=MAX_Y as f64 + 1.0).contains(&p[1])
                            && dist <= boost / 20.0 * 1.3 * dt + 1.5
                            && nq.is_some_and(|n| angle_between(n, s.q) <= 90.0 / 20.0 * 1.5 * dt + 10.0);
                        if ok {
                            s.pos = p;
                            s.q = nq.unwrap();
                            s.last_pose = Instant::now();
                            let sw = seat_world(s);
                            Pose::Ok { wid: s.wid, show: show_msg(s), feet: (sw[0], sw[1] - EYE, sw[2]) }
                        } else {
                            s.strikes += 1;
                            if s.strikes > MAX_STRIKES {
                                Pose::Kick
                            } else {
                                Pose::Bad(pose_msg(5, None, s))
                            }
                        }
                    }
                }
            }
        };
        match verdict {
            Pose::Ignore => {}
            Pose::Bad(m) => self.send(m),
            Pose::Kick => {
                self.sh.ship_release(eid, "§cСлишком много неверных поз — автовыход", true);
                self.ship_tick();
            }
            Pose::Ok { wid, show, feet } => {
                self.sh.broadcast_world(wid, show, Some(eid));
                // игрок сидит на месте пилота: другие видят его там, окно по высоте сдвигается как при ходьбе
                self.moved(Some(feet), None);
            }
        }
    }

    /// Поза корабля вида k перед игроком: 2 блока + полдлины по взгляду, нос — туда же.
    fn front_pose(&self, k: usize) -> ([f64; 3], [f64; 4]) {
        let (x, y, z, yaw) = {
            let ps = self.sh.players.lock().unwrap();
            let p = &ps[&self.eid];
            (p.x, p.y, p.z, if p.yaw.is_finite() { p.yaw as f64 } else { 0.0 })
        };
        let h = kinds()[k].half;
        // нос — туда, куда смотрит игрок: вперёд (−sin yaw, cos yaw); поворот вокруг Y на θ = −yaw уводит +Z туда же
        let th = (-yaw).to_radians() / 2.0;
        let d = 2.0 + h[2];
        let (fx, fz) = (-yaw.to_radians().sin(), yaw.to_radians().cos());
        ([x + fx * d, y + h[1] + 0.5, z + fz * d], [0.0, th.sin(), 0.0, th.cos()])
    }

    /// Корабль для команды: id задан — свой (оператору — любой); нет — свой первый (по id).
    fn my_ship(&self, arg: Option<&str>) -> Result<i32, String> {
        let st = self.sh.ships.lock().unwrap();
        match arg {
            Some(a) => {
                let id: i32 = a.parse().map_err(|_| "§cНомер корабля — число".to_string())?;
                let s = st.get(id).ok_or("§cТакого корабля нет")?;
                if s.owned_by(&self.name) || self.is_op() {
                    Ok(id)
                } else {
                    Err("§cЭто не твой корабль".into())
                }
            }
            None => st.list.iter().filter(|s| s.owned_by(&self.name)).map(|s| s.id).min().ok_or_else(|| "§cУ тебя нет кораблей".into()),
        }
    }

    pub fn ship_command(&mut self, args: &[&str]) {
        let names: Vec<&str> = kinds().iter().map(|k| k.name.as_str()).collect();
        match args.first().copied().unwrap_or("") {
            "spawn" => {
                let Some(k) = args.get(1).and_then(|n| kind_index(n)) else {
                    return self.msg(&format!("§c/ship spawn <вид>: {}", names.join(", ")));
                };
                if self.ship.is_some() {
                    return self.msg("§cСначала выйди из корабля (F)");
                }
                let (pos, q) = self.front_pose(k);
                let (id, show) = {
                    let mut st = self.sh.ships.lock().unwrap();
                    let id = st.take_id();
                    let s = Ship::new(id, k, self.wid, pos, q, None, State::World);
                    let show = show_msg(&s);
                    st.list.push(s);
                    st.save_world(self.wid);
                    (id, show)
                };
                self.sh.broadcast_world(self.wid, show, None);
                self.msg(&format!("§aКорабль {} создан, id {id}. ПКМ по нему — сесть, F — выйти", kinds()[k].title));
            }
            "remove" | "rm" => {
                let me = self.cur_pos();
                let target = match args.get(1).map(|s| s.parse::<i32>()) {
                    Some(Ok(id)) => Some(id),
                    Some(Err(_)) => return self.msg("§c/ship remove [id]"),
                    None => {
                        let st = self.sh.ships.lock().unwrap();
                        st.list
                            .iter()
                            .filter(|s| s.wid == self.wid && s.state == State::World)
                            .min_by(|a, b| {
                                let d = |s: &Ship| (s.pos[0] - me.0).powi(2) + (s.pos[1] - me.1).powi(2) + (s.pos[2] - me.2).powi(2);
                                d(a).total_cmp(&d(b))
                            })
                            .map(|s| s.id)
                    }
                };
                let Some(id) = target else { return self.msg("§cКораблей здесь нет") };
                let pilot = self.sh.ships.lock().unwrap().get(id).map(|s| s.pilot);
                let Some(pilot) = pilot else { return self.msg("§cТакого корабля нет") };
                if let Some(pe) = pilot {
                    // пилоту — выход (телепорт не нужен, корабля не станет: ставим его рядом, пока корабль ещё есть)
                    self.sh.ship_release(pe, "§eКорабль убран", true);
                }
                let (wid, owner) = {
                    let mut st = self.sh.ships.lock().unwrap();
                    // между блокировками корабль мог убрать другой оператор — без паники под замком
                    let Some(i) = st.list.iter().position(|s| s.id == id) else { return self.msg("§cКорабль уже убран") };
                    let s = st.list.remove(i);
                    st.save_world(s.wid);
                    (s.wid, s.owner)
                };
                self.sh.broadcast_world(wid, hide_msg(id), None);
                if let Some(o) = owner {
                    self.sh.send_marks_to(&o);
                }
                self.ship_tick();
                self.msg(&format!("§aКорабль {id} убран"));
            }
            "call" => {
                if self.ship.is_some() {
                    return self.msg("§cТы пилот — сначала выйди (F)");
                }
                let id = match self.my_ship(args.get(1).copied()) {
                    Ok(id) => id,
                    Err(e) => return self.msg(&e),
                };
                let k = self.sh.ships.lock().unwrap().get(id).map(|s| s.kind).unwrap_or(0);
                let (pos, q) = self.front_pose(k);
                let res: Result<(Option<usize>, Vec<u8>, Option<String>), String> = {
                    let mut st = self.sh.ships.lock().unwrap();
                    let wid = self.wid;
                    let Some(s) = st.get_mut(id) else { return self.msg("§cТакого корабля нет") };
                    if s.pilot.is_some() {
                        Err("§cНа корабле летит другой игрок".into())
                    } else {
                        let mut ok = true;
                        if s.state == State::Destroyed {
                            let left = (s.destroyed_at + RESPAWN_SECS).saturating_sub(unix_now());
                            if left > 0 {
                                ok = false;
                            } else {
                                let sts = s.stats();
                                s.hull = sts.hull_max;
                                s.shield = sts.shield_max;
                            }
                        }
                        if !ok {
                            let left = (s.destroyed_at + RESPAWN_SECS).saturating_sub(unix_now());
                            Err(format!("§cКорабль восстанавливается, ещё {left} с"))
                        } else {
                            let old = (s.state == State::World).then_some(s.wid);
                            let old_wid = s.wid;
                            s.wid = wid;
                            s.pos = pos;
                            s.q = q;
                            s.state = State::World;
                            s.warp_charge = None;
                            s.strikes = 0;
                            let show = show_msg(s);
                            let owner = s.owner.clone();
                            st.save_world(old_wid);
                            if old_wid != wid {
                                st.save_world(wid);
                            }
                            Ok((old, show, owner))
                        }
                    }
                };
                match res {
                    Err(e) => self.msg(&e),
                    Ok((old, show, owner)) => {
                        if let Some(ow) = old {
                            self.sh.broadcast_world(ow, hide_msg(id), None);
                        }
                        self.sh.broadcast_world(self.wid, show, None);
                        if let Some(o) = owner {
                            self.sh.send_marks_to(&o);
                        }
                        self.msg(&format!("§aКорабль {id} вызван. ПКМ по нему — сесть, F — выйти"));
                    }
                }
            }
            "store" => {
                let id = match self.my_ship(args.get(1).copied()) {
                    Ok(id) => id,
                    Err(e) => return self.msg(&e),
                };
                let res: Result<(usize, Option<String>), &str> = {
                    let mut st = self.sh.ships.lock().unwrap();
                    let Some(s) = st.get_mut(id) else { return self.msg("§cТакого корабля нет") };
                    if s.pilot.is_some() {
                        Err("§cНа корабле кто-то летит")
                    } else if s.state != State::World {
                        Err("§cКорабль не в мире")
                    } else {
                        s.state = State::Hangar;
                        s.warp_charge = None;
                        let r = (s.wid, s.owner.clone());
                        st.save_world(r.0);
                        Ok(r)
                    }
                };
                match res {
                    Err(e) => self.msg(e),
                    Ok((wid, owner)) => {
                        self.sh.broadcast_world(wid, hide_msg(id), None);
                        if let Some(o) = owner {
                            self.sh.send_marks_to(&o);
                        }
                        self.msg(&format!("§aКорабль {id} убран в ангар"));
                    }
                }
            }
            "hurt" => {
                let Some(amount) = args.get(1).and_then(|a| a.parse::<f64>().ok()).filter(|a| a.is_finite() && *a > 0.0) else {
                    return self.msg("§c/ship hurt <урон> [id]");
                };
                let id = match args.get(2) {
                    Some(a) => match a.parse::<i32>() {
                        Ok(id) => Some(id),
                        Err(_) => return self.msg("§c/ship hurt <урон> [id]"),
                    },
                    None => self.ship.or_else(|| {
                        let me = self.cur_pos();
                        let st = self.sh.ships.lock().unwrap();
                        st.list
                            .iter()
                            .filter(|s| s.wid == self.wid && s.state == State::World)
                            .min_by(|a, b| {
                                let d = |s: &Ship| (s.pos[0] - me.0).powi(2) + (s.pos[1] - me.1).powi(2) + (s.pos[2] - me.2).powi(2);
                                d(a).total_cmp(&d(b))
                            })
                            .map(|s| s.id)
                    }),
                };
                let Some(id) = id else { return self.msg("§cКораблей здесь нет") };
                match self.sh.ship_damage(id, amount) {
                    None => self.msg("§cКорабля нет в мире"),
                    Some((_, _, true)) => self.msg(&format!("§eКорабль {id}: урон {amount:.0} — уничтожен")),
                    Some((h, s, false)) => self.msg(&format!("§eКорабль {id}: урон {amount:.0}, прочность {h:.0}, щит {s:.0}")),
                }
                self.ship_tick(); // если пилот — я и корабль уничтожен: телепорт к месту взрыва
            }
            "fit" => {
                let (Some(slot), Some(modname)) = (args.get(1).and_then(|s| s.parse::<usize>().ok()), args.get(2)) else {
                    return self.msg("§c/ship fit <слот> <модуль|none> [id]");
                };
                let id = match self.my_ship(args.get(3).copied()) {
                    Ok(id) => id,
                    Err(e) => return self.msg(&e),
                };
                let module = if modname.eq_ignore_ascii_case("none") || *modname == "-" {
                    None
                } else {
                    match shipmods::get(modname) {
                        Some(m) => Some(m),
                        None => {
                            let all: Vec<&str> = shipmods::MODULES.iter().map(|m| m.id).collect();
                            return self.msg(&format!("§cНет модуля {modname}. Есть: {}", all.join(", ")));
                        }
                    }
                };
                let res: Result<String, String> = {
                    let mut st = self.sh.ships.lock().unwrap();
                    let Some(s) = st.get_mut(id) else { return self.msg("§cТакого корабля нет") };
                    let slots = hull_of(s.kind).slots;
                    if s.pilot.is_some() {
                        Err("§cНа корабле кто-то летит".into())
                    } else if s.state == State::Destroyed {
                        Err("§cКорабль уничтожен".into())
                    } else if slot >= slots.len() {
                        let l: Vec<String> = slots.iter().enumerate().map(|(i, s)| format!("{i} {}", s.id())).collect();
                        Err(format!("§cСлоты: {}", l.join(", ")))
                    } else if module.is_some_and(|m| m.slot != slots[slot]) {
                        Err(format!("§cМодуль {} — для слота «{}», а слот {slot} — «{}»", module.unwrap().id, module.unwrap().slot.title(), slots[slot].title()))
                    } else {
                        if s.mods.len() < slots.len() {
                            s.mods.resize(slots.len(), None);
                        }
                        s.mods[slot] = module.map(|m| m.id.to_string());
                        s.clamp();
                        let wid = s.wid;
                        st.save_world(wid);
                        Ok(format!("§aКорабль {id}, слот {slot} ({}): {}", slots[slot].title(), module.map_or("пусто", |m| m.title)))
                    }
                };
                match res {
                    Ok(m) | Err(m) => self.msg(&m),
                }
            }
            "info" => {
                let id = match args.get(1) {
                    Some(a) => self.my_ship(Some(a)),
                    None => self.ship.ok_or(()).or_else(|_| self.my_ship(None)),
                };
                let id = match id {
                    Ok(id) => id,
                    Err(e) => return self.msg(&e),
                };
                let lines: Vec<String> = {
                    let st = self.sh.ships.lock().unwrap();
                    let Some(s) = st.get(id) else { return self.msg("§cТакого корабля нет") };
                    let h = hull_of(s.kind);
                    let sts = s.stats();
                    let mut l = vec![
                        format!("§fКорабль {} — {} ({}, {}), {}{}", s.id, kinds()[s.kind].title, h.class, h.role, s.state.title(),
                            s.owner.as_ref().map_or(String::from(", общий"), |o| format!(", владелец {o}"))),
                        format!("§7Прочность {:.0}/{:.0}, щит {:.0}/{:.0} (+{}/с){}", s.hull, sts.hull_max, s.shield, sts.shield_max, sts.shield_regen,
                            if s.in_combat() { " §cв бою" } else { "" }),
                        format!("§7Скорость {}, форсаж {}, поворот ×{}; варп: {}", sts.speed, sts.boost, sts.turn_mul,
                            if sts.warp_charge > 0.0 { format!("зарядка {} с, перезарядка {} с", sts.warp_charge, sts.warp_cooldown) } else { "нет".into() }),
                    ];
                    for (i, slot) in h.slots.iter().enumerate() {
                        let m = s.mods.get(i).and_then(|m| m.as_deref()).and_then(shipmods::get);
                        l.push(match m {
                            Some(m) => format!("§7 {i} {}: §f{} §7({})", slot.title(), m.title, shipmods::describe(m)),
                            None => format!("§7 {i} {}: —", slot.title()),
                        });
                    }
                    l
                };
                for l in lines {
                    self.msg(&l);
                }
            }
            "give" => {
                let Some(nick) = args.get(1) else { return self.msg("§c/ship give <ник> [вид]") };
                let k = match args.get(2) {
                    Some(n) => match kind_index(n) {
                        Some(k) => k,
                        None => return self.msg(&format!("§cВиды: {}", names.join(", "))),
                    },
                    None => kind_index("corabll").unwrap_or(0),
                };
                let wid = self.sh.players.lock().unwrap().values().find(|p| p.name.eq_ignore_ascii_case(nick)).map_or(SPACE, |p| p.wid);
                let id = {
                    let mut st = self.sh.ships.lock().unwrap();
                    let id = st.take_id();
                    st.list.push(Ship::new(id, k, wid, [0.0; 3], [0.0, 0.0, 0.0, 1.0], Some(nick.to_lowercase()), State::Hangar));
                    st.save_world(wid);
                    id
                };
                self.msg(&format!("§a{nick}: выдан корабль {}, id {id} (в ангаре)", kinds()[k].name));
                if !nick.eq_ignore_ascii_case(&self.name) {
                    self.sh.tell(nick, &format!("§aТебе выдан корабль {}. /ship call {id} — вызвать", kinds()[k].title));
                }
            }
            "list" => {
                let all = args.get(1).copied() == Some("all");
                let rows: Vec<String> = {
                    let st = self.sh.ships.lock().unwrap();
                    st.list
                        .iter()
                        .filter(|s| all || s.owned_by(&self.name))
                        .map(|s| {
                            format!(
                                "§7#{} {} [{}] {} {} ({:.0} {:.0} {:.0}){}",
                                s.id,
                                kinds()[s.kind].name,
                                s.owner.as_deref().unwrap_or("-"),
                                s.state.title(),
                                if s.wid == SPACE { "космос" } else { "земля" },
                                s.pos[0],
                                s.pos[1],
                                s.pos[2],
                                if s.pilot.is_some() { " §eпилот" } else { "" }
                            )
                        })
                        .collect()
                };
                self.msg(&format!("§7Кораблей: {}", rows.len()));
                for r in rows {
                    self.msg(&r);
                }
            }
            "tp" => {
                let Some(id) = args.get(1).and_then(|s| s.parse::<i32>().ok()) else { return self.msg("§c/ship tp <id>") };
                if self.ship.is_some() {
                    return self.msg("§cСначала выйди из корабля (F)");
                }
                let spot = {
                    let st = self.sh.ships.lock().unwrap();
                    st.get(id).filter(|s| s.state == State::World).map(|s| (s.wid, exit_spot(&self.sh.worlds[s.wid].lock().unwrap(), s)))
                };
                let Some((wid, (x, y, z))) = spot else { return self.msg("§cТакого корабля в мире нет") };
                if wid != self.wid {
                    self.switch_world(wid);
                }
                self.teleport_world(x, y, z, 0.0, 0.0);
            }
            _ => {
                self.msg("§c/ship call [id] | store [id] | info [id] | list");
                if self.can("ship") {
                    self.msg(&format!("§c/ship spawn <вид> | remove [id] | tp <id>; виды: {}", names.join(", ")));
                }
                if self.can("ship.admin") {
                    self.msg("§c/ship hurt <урон> [id] | fit <слот> <модуль|none> [id] | give <ник> [вид] | list all");
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn kinds_table() {
        let k = kind_index("corabll").expect("corabll в таблице");
        assert!(kinds()[k].boost >= 50.0);
        assert!(kinds()[k].half[2] > 5.0);
    }

    #[test]
    fn quat_math() {
        let th = std::f64::consts::FRAC_PI_2 / 2.0; // 90° вокруг Y: +Z → +X
        let q = [0.0, th.sin(), 0.0, th.cos()];
        let v = rot(q, [0.0, 0.0, 1.0]);
        assert!((v[0] - 1.0).abs() < 1e-9 && v[2].abs() < 1e-9);
        let back = rot(conj(q), v);
        assert!((back[2] - 1.0).abs() < 1e-9);
        assert!((angle_between(q, [0.0, 0.0, 0.0, 1.0]) - 90.0).abs() < 1e-6);
    }

    #[test]
    fn look_rotation() {
        for f in [[0.0, 0.0, 1.0], [1.0, 0.0, 0.0], [0.3, -0.8, -0.52], [-0.6, 0.64, 0.48], [0.0, 1.0, 0.0]] {
            let n = (f[0] * f[0] + f[1] * f[1] + f[2] * f[2] as f64).sqrt();
            let f = [f[0] / n, f[1] / n, f[2] / n];
            let v = rot(look_q(f), [0.0, 0.0, 1.0]);
            assert!((v[0] - f[0]).abs() < 1e-9 && (v[1] - f[1]).abs() < 1e-9 && (v[2] - f[2]).abs() < 1e-9, "{f:?} → {v:?}");
            // без крена: «левый борт» (+X корабля) горизонтален
            let side = rot(look_q(f), [1.0, 0.0, 0.0]);
            assert!(side[1].abs() < 1e-9);
        }
    }

    #[test]
    fn stats_from_mods() {
        let k = kind_index("corabll").unwrap();
        let st = stats_for(k, &starter_mods(k));
        assert_eq!((st.speed, st.boost, st.hull_max, st.shield_max, st.warp_charge, st.warp_cooldown), (30.0, 50.0, 400.0, 100.0, 5.0, 60.0));
        let bare = stats_for(k, &[]);
        assert_eq!((bare.speed, bare.boost, bare.shield_max, bare.warp_charge), (10.0, 15.0, 0.0, 0.0));
        let mut m = starter_mods(k);
        m[2] = Some("armor_2".into());
        m[0] = Some("engine_3".into());
        let st = stats_for(k, &m);
        assert_eq!((st.hull_max, st.shield_max, st.boost, st.turn_mul), (700.0, 0.0, 75.0, 1.2));
        // модуль не в своём слоте не работает
        let mut m = starter_mods(k);
        m[3] = Some("engine_2".into());
        assert_eq!(stats_for(k, &m).speed, 30.0);
    }

    #[test]
    fn warp_destination() {
        let m = Mark { id: "planet0".into(), name: "Зелёная".into(), pos: [-18000.0, -3000.0, 12000.0], r: 2500.0, rgb: 0, kind: 1 };
        let (p, q) = warp_dest([0.5, 70.0, 0.5], &m);
        let d = ((p[0] - m.pos[0]).powi(2) + (p[1] - m.pos[1]).powi(2) + (p[2] - m.pos[2]).powi(2)).sqrt();
        assert!((d - 2900.0).abs() < 1e-6, "{d}");
        // нос смотрит на центр цели
        let f = rot(q, [0.0, 0.0, 1.0]);
        let to = [(m.pos[0] - p[0]) / d, (m.pos[1] - p[1]) / d, (m.pos[2] - p[2]) / d];
        assert!((f[0] - to[0]).abs() < 1e-9 && (f[1] - to[1]).abs() < 1e-9 && (f[2] - to[2]).abs() < 1e-9);
        let sun = Mark { kind: 0, r: 6000.0, ..m };
        let (p, _) = warp_dest([0.0, 0.0, 0.0], &sun);
        let d = ((p[0] - sun.pos[0]).powi(2) + (p[1] - sun.pos[1]).powi(2) + (p[2] - sun.pos[2]).powi(2)).sqrt();
        assert!((d - 7500.0).abs() < 1e-6);
    }

    #[test]
    fn marks_and_perms() {
        let st = Ships { list: Vec::new(), next: 1, dirs: Vec::new(), pending_tp: HashMap::new(), nav: HashMap::new(), last_save: Instant::now(), dirty: false };
        assert!(marks_for(&st, "x", crate::EARTH).is_empty());
        let m = marks_for(&st, "x", SPACE);
        assert_eq!(m[0].id, "sun");
        assert_eq!(m.iter().filter(|m| m.kind == 1).count(), 10);
        assert_eq!(find_mark(&m, "planet0").unwrap().name, "Зелёная");
        assert_eq!(find_mark(&m, "марс").unwrap().id, "planet2");
        assert_eq!(find_mark(&m, "1").unwrap().id, "sun");
        let msg = marks_msg(&m);
        assert_eq!(msg[msg.iter().position(|&b| b == 11).unwrap() + 1..][..2], (m.len() as u16).to_be_bytes());
        assert_eq!(ship_perm(&["call"]), None);
        assert_eq!(ship_perm(&["list"]), None);
        assert_eq!(ship_perm(&["list", "all"]), Some("ship.admin"));
        assert_eq!(ship_perm(&["hurt", "5"]), Some("ship.admin"));
        assert_eq!(ship_perm(&["spawn", "corabll"]), Some("ship"));
    }

    /// Файл v1 (без owner/state/hull/mods) читается: общий корабль в мире, стартовый набор, прочность полная.
    #[test]
    fn load_v1_file() {
        let dir = std::env::temp_dir().join(format!("mc189-ships-v1-{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        std::fs::write(dir.join("ships.json"), r#"{"next": 5, "ships": [{"id": 3, "kind": "corabll", "x": 1.0, "y": 70.0, "z": 2.0, "q": [0,0,0,1]}]}"#).unwrap();
        let st = Ships::load(vec![dir.clone()]);
        let s = st.get(3).unwrap();
        assert_eq!(s.state, State::World);
        assert!(s.owner.is_none());
        assert_eq!((s.hull, s.shield), (400.0, 100.0));
        assert_eq!(s.mods[0].as_deref(), Some("engine_1"));
        assert_eq!(st.next, 5);
        // запись и чтение v2
        st.save_world(0);
        let st2 = Ships::load(vec![dir.clone()]);
        assert_eq!(st2.get(3).unwrap().mods, s.mods);
        let _ = std::fs::remove_dir_all(&dir);
    }
}
