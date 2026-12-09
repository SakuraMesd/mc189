//! Корабли (порт полёта из HokaOdyssey/vessels): хранятся по мирам в <папка мира>/ships.json, видны всем игрокам мира.
//! Пилот летит клиентской физикой (поза 20 Гц), сервер только проверяет позу (как VesselMath.check) и рассылает её другим.
//! Корабли v2 (docs/SHIPS-V2.md): корпус и модули (shipmods.rs), владелец и ангар, прочность и щит, урон и уничтожение,
//! метки навигации, выбор цели и короткий варп. Навигация v2 (docs/NAV-V2.md): точки из navpoints.rs, мини-варп на 5000
//! блоков, единицы (км / св. годы).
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
//!     11 MARKS u16 n × (string id, string название, f64 x,y,z, f32 радиус, i32 RGB,
//!              u8 вид 0 солнце/1 планета/2 станция/3 корабль/4 точка, string описание) — docs/NAV-V2.md §4
//!     12 NAV   string id выбранной цели ("" — нет)
//!   клиент → сервер "MC189|ShipC": 1 POSE f64 x,y,z, f32 qx,qy,qz,qw (20 Гц) | 2 BOARD i32 id | 3 EXIT |
//!     4 WARP (начать зарядку мини-варпа: 5000 блоков к цели или по носу; повторно — отменить) | 5 NAV string id ("" — снять)
//! Координаты — МИРОВЫЕ (Y мира, не окна клиента). Кватернион (x,y,z,w) поворачивает вектор системы корабля
//! (нос +Z, верх +Y, левый борт +X) в мировую. Виды — loader/res/mc189_ships.txt (общий с клиентом).
use crate::proto::*;
use crate::shipmods::{self, Effect, Slot};
use crate::world::{World, AIR, MAX_Y, MIN_Y};
use crate::planet_transit::{self as pt, Dir, Transit};
use crate::wrap;
use crate::{chat_packet, planet_world, send, Conn, Shared, SPACE};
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
/// Запас хода копится не дольше стольких секунд (пачка поз после задержки сервера или сети укладывается в него).
const BUDGET_SECS: f64 = 3.0;
/// Допуск на позу, блоков (округления, повороты корпуса).
const POSE_SLACK: f64 = 1.5;

/// Проверка скорости корабля по пути, а не по времени прихода: запас хода копится по часам сервера со скоростью
/// форсажа ×1.3 (не больше чем за BUDGET_SECS), каждая принятая поза тратит пройденное. Раньше расстояние сравнивалось
/// с «временем с прошлой принятой позы»: после любой задержки сервера (генерация столбцов) позы приходили пачкой,
/// почти все отбрасывались как слишком частые, а следующая — на несколько тиков дальше — получала откат (CORRECT,
/// корабль вставал) и штраф; за ~100 таких пилота выкидывало из корабля.
#[derive(Clone, Copy, Debug)]
pub struct PoseBudget {
    tokens: f64,
    at: Instant,
}

impl PoseBudget {
    pub fn new(now: Instant) -> Self {
        Self { tokens: 0.0, at: now }
    }

    /// Поза на dist блоков при скорости rate (блоков/с): пропустить ли; пропущенная тратит запас.
    pub fn allow(&mut self, now: Instant, rate: f64, dist: f64) -> bool {
        self.allow_slack(now, rate, dist, POSE_SLACK)
    }

    /// То же с своим допуском (поворот: градусы).
    pub fn allow_slack(&mut self, now: Instant, rate: f64, dist: f64, slack: f64) -> bool {
        let el = now.saturating_duration_since(self.at).as_secs_f64();
        self.at = now;
        self.tokens = (self.tokens + el * rate).min(rate * BUDGET_SECS);
        if dist <= self.tokens + slack {
            self.tokens = (self.tokens - dist).max(0.0);
            true
        } else {
            false
        }
    }
}
/// Поворот корабля по запасу (как ход): градусов в секунду и допуск, градусов. У клиента крен до 6°/тик, рыскание
/// ~2.8, тангаж ~2 (вместе ~7°/тик = 140°/с, с навыком больше) — предел 12°/тик с запасом. Раньше угол сравнивался
/// с «временем с прошлой принятой позы»: после задержки поза на ~9 тиков разворота получала откат и штраф.
const TURN_RATE: f64 = 240.0;
const TURN_SLACK: f64 = 15.0;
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

/// Характеристики корабля для пилота с навыками (skills.rs): пилотирование — скорость, форсаж, поворот;
/// навигация — зарядка и перезарядка варпа.
pub fn pilot_stats(mut s: Stats, piloting: u32, navigation: u32) -> Stats {
    s.speed *= crate::skills::speed_mult(piloting);
    s.boost *= crate::skills::speed_mult(piloting);
    s.turn_mul *= crate::skills::turn_mult(piloting);
    s.warp_charge *= crate::skills::warp_charge_mult(navigation);
    s.warp_cooldown *= crate::skills::warp_cooldown_mult(navigation);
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
    /// последняя принятая поза
    last_pose: Instant,
    /// последняя пришедшая поза (принятая или нет) — для автовыхода «нет связи»
    last_seen: Instant,
    /// запас хода для проверки поз (`PoseBudget`)
    budget: PoseBudget,
    /// запас поворота, градусов (тот же `PoseBudget`: после задержки пачка поз с разворотом тоже проходит)
    turn: PoseBudget,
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
    /// счётчик переездов между мирами (в файле `wgen`): процесс оборвался между записями двух ships.json —
    /// корабль окажется в обоих, при загрузке берётся запись с большим счётчиком (`Ships::load`)
    wgen: u64,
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
            last_seen: Instant::now(),
            budget: PoseBudget::new(Instant::now()),
            turn: PoseBudget::new(Instant::now()),
            owner,
            state,
            destroyed_at: 0,
            hull: st.hull_max,
            shield: st.shield_max,
            mods,
            last_damage: None,
            warp_charge: None,
            warp_ready: None,
            wgen: 0,
        }
    }

    fn stats(&self) -> Stats {
        stats_for(self.kind, &self.mods)
    }

    /// Бур в отсеке (в своём слоте): (дальность, мощность).
    fn drill(&self) -> Option<(f64, f64)> {
        let h = hull_of(self.kind);
        self.mods.iter().enumerate().find_map(|(i, m)| {
            let m = m.as_deref().and_then(shipmods::get)?;
            match m.fx {
                Effect::Drill { range, power } if h.slots.get(i) == Some(&m.slot) => Some((range, power)),
                _ => None,
            }
        })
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
                sh.wgen = e["wgen"].as_u64().unwrap_or(0);
                // один id в двух файлах (оборвалась смена мира между записями) — новее тот, у кого счётчик больше
                match s.list.iter_mut().find(|o| o.id == sh.id) {
                    Some(o) if o.wgen < sh.wgen => *o = sh,
                    Some(_) => {}
                    None => s.list.push(sh),
                }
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
                // замкнутый мир планеты: в файл — канонические x и z (docs/PLANETS-V3.md B.2)
                json!({"id": s.id, "kind": kinds()[s.kind].name, "x": wrap::canon(s.wid, s.pos[0]), "y": s.pos[1], "z": wrap::canon(s.wid, s.pos[2]), "q": s.q,
                    "owner": s.owner, "state": s.state.id(), "destroyed_at": s.destroyed_at, "hull": s.hull, "shield": s.shield,
                    "mods": s.mods, "wgen": s.wgen})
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

    /// Корабль переехал из мира old в мир nw (счётчик `wgen` уже увеличен): сначала новый файл, потом старый —
    /// оборвётся между ними, корабль будет в обоих, и загрузка возьмёт новую запись (а не потеряет его).
    fn save_moved(&self, old: usize, nw: usize) {
        if old != nw {
            self.save_world(nw);
        }
        self.save_world(old);
    }

    pub fn save_all(&self) {
        for wid in 0..self.dirs.len() {
            self.save_world(wid);
        }
    }

    /// Припаркованные в мире wid корабли (без пилота), чья позиция попадает под hit, — в точку to (новая башня ИИ
    /// при старте, docs/TOWERS-DRILL-5G.md §2.3). Возвращает их число; файл мира записывается.
    pub fn relocate(&mut self, wid: usize, hit: &dyn Fn(f64, f64, f64) -> bool, to: [f64; 3]) -> usize {
        let mut n = 0;
        for s in self.list.iter_mut().filter(|s| s.wid == wid && s.state == State::World && s.pilot.is_none()) {
            if hit(s.pos[0], s.pos[1], s.pos[2]) {
                s.pos = to;
                n += 1;
            }
        }
        if n > 0 {
            self.save_world(wid);
        }
        n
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
    /// 0 солнце, 1 планета, 2 станция, 3 корабль, 4 точка
    pub kind: u8,
    /// описание (панель «Информация» у клиента)
    pub info: String,
}

/// Метки игрока name в мире wid: точки навигации этого мира (navpoints.json) и, в космосе, свои корабли в мире.
fn marks_for(st: &Ships, name: &str, wid: usize) -> Vec<Mark> {
    let mut v: Vec<Mark> = crate::navpoints::points()
        .lock()
        .unwrap()
        .list
        .iter()
        .filter(|p| p.world == wid)
        .map(|p| Mark { id: p.id.clone(), name: p.title.clone(), pos: p.pos, r: p.radius, rgb: p.rgb, kind: p.kind, info: p.info.clone() })
        .collect();
    // мир планеты: живые башни ИИ (вид 5; старый клиент покажет «Точка»)
    v.extend(crate::towers::alive_marks(wid));
    if wid != SPACE {
        return v;
    }
    for s in st.list.iter().filter(|s| s.wid == wid && s.state == State::World && s.owned_by(name)) {
        let sts = s.stats();
        v.push(Mark {
            id: format!("ship{}", s.id),
            name: format!("Мой корабль {}", s.id),
            pos: s.pos,
            r: 0.0,
            rgb: 0x55FF55,
            kind: 3,
            info: format!("Корпус {:.0}/{:.0}, щит {:.0}/{:.0}", s.hull.max(0.0), sts.hull_max, s.shield.max(0.0), sts.shield_max),
        });
    }
    v
}

/// Метки — в образах, ближайших к зрителю (x, z) мира wid (в незамкнутом мире без изменений).
fn marks_near(mut v: Vec<Mark>, wid: usize, x: f64, z: f64) -> Vec<Mark> {
    if wrap::period(wid).is_some() {
        for m in v.iter_mut() {
            m.pos[0] = wrap::near(wid, x, m.pos[0]);
            m.pos[2] = wrap::near(wid, z, m.pos[2]);
        }
    }
    v
}

/// Расстояние для игрока: в космосе 1 блок = 1 км, от 1000 блоков — световые годы (1000 блоков = 1 св. год,
/// одна цифра после запятой); на Земле — блоки.
pub fn fmt_dist(d: f64, wid: usize) -> String {
    if wid != SPACE {
        return format!("{:.0} б", d);
    }
    if d < 1000.0 {
        format!("{:.0} км", d)
    } else {
        format!("{} св. лет", format!("{:.1}", d / 1000.0).replace('.', ","))
    }
}

/// Скорость для игрока: в космосе км/с, на Земле б/с.
pub fn speed_unit(wid: usize) -> &'static str {
    if wid == SPACE { "км/с" } else { "б/с" }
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

/// Длина мини-варпа, блоки.
const WARP_JUMP: f64 = 5000.0;
/// Отрезок прыжка не входит ближе 400 блоков к поверхности модели тела (s = 400).
const BODY_MARGIN: f64 = 400.0;
/// Граница карты космоса для конца прыжка по X/Z и запас по высоте.
const WARP_XZ: f64 = 199_000.0;
const WARP_Y_PAD: f64 = 16.0;
/// Место занято блоками — назад по пути шагами по 64, до 20 шагов.
const WARP_BACK_STEP: f64 = 64.0;
const WARP_BACK_TRIES: usize = 20;

/// Стоп-радиус прыжка к цели: планета — радиус + 400, солнце — радиус + 1500, остальное — радиус + 80.
fn warp_offset(m: &Mark) -> f64 {
    match m.kind {
        0 => m.r + 1500.0,
        1 => m.r + 400.0,
        _ => m.r + 80.0,
    }
}

fn sub(a: [f64; 3], b: [f64; 3]) -> [f64; 3] {
    [a[0] - b[0], a[1] - b[1], a[2] - b[2]]
}

fn dot(a: [f64; 3], b: [f64; 3]) -> f64 {
    a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
}

fn along(p: [f64; 3], d: [f64; 3], t: f64) -> [f64; 3] {
    [p[0] + d[0] * t, p[1] + d[1] * t, p[2] + d[2] * t]
}

/// Отрезок мини-варпа (без проверки блоков): (направление, длина).
/// Направление — на центр цели, нет цели — нос; длина 5000, к близкой цели — до стоп-радиуса; отрезок обрезается
/// на s = 400 от модели любого тела bodies (центр, радиус; по шагу вдоль отрезка) и у края карты. Err — прыгать некуда.
fn warp_path(from: [f64; 3], nose: [f64; 3], target: Option<&Mark>, bodies: &[([f64; 3], f64)]) -> Result<([f64; 3], f64), &'static str> {
    let mut len = WARP_JUMP;
    let dir = match target {
        Some(m) => {
            let d = sub(m.pos, from);
            let n = dot(d, d).sqrt();
            let stop = warp_offset(m);
            if n <= stop + 1.0 {
                return Err("Цель рядом");
            }
            len = len.min(n - stop);
            [d[0] / n, d[1] / n, d[2] / n]
        }
        None => {
            let n = dot(nose, nose).sqrt();
            if !(n > 1e-9) {
                return Err("Некуда прыгнуть");
            }
            [nose[0] / n, nose[1] / n, nose[2] / n]
        }
    };
    // тела: остановка на s = 400 (расстояние до поверхности МОДЕЛИ, скруглённого куба, PLANETS-V3 D.4), а не по шару:
    // по диагонали модель достаёт до 1.44 r. Начало уже в оболочке (s ≤ 400, у самой планеты): от тела — можно
    // (уйти с орбиты), на тело (путь дошёл бы до s ≤ 0) — нельзя.
    for (c, r) in bodies {
        let s_at = |t: f64| crate::space::shell_s(*c, *r, along(from, dir, t));
        if s_at(0.0) <= BODY_MARGIN {
            let mut t = 0.0;
            while t < len {
                let s = s_at(t);
                if s <= 0.0 {
                    return Err("Впереди планета — развернись");
                }
                t += s.max(0.5);
            }
            continue;
        }
        let mut t = 0.0;
        for _ in 0..4000 {
            let gap = s_at(t) - BODY_MARGIN;
            if gap <= 0.02 || t >= len {
                break;
            }
            t += gap; // s меняется не быстрее 1 на блок — дальше этого шага граница не лежит
        }
        if t < len && s_at(t) - BODY_MARGIN <= 0.02 {
            len = t;
        }
    }
    // край карты: |x|,|z| ≤ 199 000, Y — в мире с запасом 16
    let lim = [(WARP_XZ, -WARP_XZ), (MAX_Y as f64 - WARP_Y_PAD, MIN_Y as f64 + WARP_Y_PAD), (WARP_XZ, -WARP_XZ)];
    for k in 0..3 {
        let (hi, lo) = lim[k];
        if dir[k] > 1e-12 {
            len = len.min(((hi - from[k]) / dir[k]).max(0.0));
        } else if dir[k] < -1e-12 {
            len = len.min(((lo - from[k]) / dir[k]).max(0.0));
        }
    }
    if len < 1.0 {
        return Err("Некуда прыгнуть");
    }
    Ok((dir, len))
}

/// Место входа в мир планеты (p на Y_IN) занято блоками — вверх: шагами по 16 до Y_OUT − 32 (чтобы сразу не сработал
/// выход), потом (вся высота до выхода застроена) — дальше по 64 до 20 раз; свободного нет — последняя проба.
fn free_entry(w: &World, kind: usize, p: [f64; 3], q: [f64; 4], y_out: f64) -> [f64; 3] {
    let below = (0..).map(|k| p[1] + 16.0 * k as f64).take_while(|y| *y <= y_out - 32.0);
    let above = (1..=pt::OUT_TRIES).map(|k| (y_out - 32.0).max(p[1]) + k as f64 * pt::OUT_STEP);
    let mut last = p;
    for y in below.chain(above).filter(|y| *y <= MAX_Y as f64 - 16.0) {
        last = [p[0], y, p[2]];
        if !box_hits_blocks(w, kind, last, q) {
            return last;
        }
    }
    last
}

/// Коробка корабля вида kind в позе (p, q) задевает непустой блок мира?
fn box_hits_blocks(w: &World, kind: usize, p: [f64; 3], q: [f64; 4]) -> bool {
    let h = kinds()[kind].half;
    // габарит повёрнутой коробки по осям мира
    let mut ext = [0.0f64; 3];
    for (i, axis) in [[1.0, 0.0, 0.0], [0.0, 1.0, 0.0], [0.0, 0.0, 1.0]].iter().enumerate() {
        let a = rot(q, *axis);
        for k in 0..3 {
            ext[k] += a[k].abs() * h[i];
        }
    }
    let lo: Vec<i32> = (0..3).map(|k| (p[k] - ext[k]).floor() as i32).collect();
    let hi: Vec<i32> = (0..3).map(|k| (p[k] + ext[k]).floor() as i32).collect();
    let inv = conj(q);
    // по кубам 16³: каждый куб генерируется один раз
    for cx in lo[0] >> 4..=hi[0] >> 4 {
        for cy in lo[1] >> 4..=hi[1] >> 4 {
            for cz in lo[2] >> 4..=hi[2] >> 4 {
                let Some(c) = w.cube(cx, cy, cz, &mut None) else { continue };
                for x in lo[0].max(cx * 16)..=hi[0].min(cx * 16 + 15) {
                    for y in lo[1].max(cy * 16)..=hi[1].min(cy * 16 + 15) {
                        for z in lo[2].max(cz * 16)..=hi[2].min(cz * 16 + 15) {
                            let b = c[(((y & 15) << 8) | ((z & 15) << 4) | (x & 15)) as usize];
                            if b == AIR {
                                continue;
                            }
                            // центр блока в системе корабля внутри коробки, расширенной на полблока
                            let l = rot(inv, [x as f64 + 0.5 - p[0], y as f64 + 0.5 - p[1], z as f64 + 0.5 - p[2]]);
                            if l[0].abs() <= h[0] + 0.5 && l[1].abs() <= h[1] + 0.5 && l[2].abs() <= h[2] + 0.5 {
                                return true;
                            }
                        }
                    }
                }
            }
        }
    }
    false
}

/// Тела космоса (центр, радиус) для обрезки отрезка прыжка.
fn space_bodies() -> Vec<([f64; 3], f64)> {
    crate::space::bodies().iter().map(|b| ([b.x as f64, b.y as f64, b.z as f64], b.r as f64)).collect()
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
pub(crate) fn look_q(f: [f64; 3]) -> [f64; 4] {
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

/// Расстояние от точки до ориентированной коробки корабля (0 — внутри). В замкнутом мире — до ближайшего образа.
fn dist_to_box(s: &Ship, p: [f64; 3]) -> f64 {
    let p = [wrap::near(s.wid, s.pos[0], p[0]), p[1], wrap::near(s.wid, s.pos[2], p[2])];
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

/// Корабль для SHOW: снимок под замком кораблей, пакет — под каждого зрителя (замкнутый мир: свой образ).
#[derive(Clone)]
pub struct Shown {
    wid: usize,
    id: i32,
    kind: usize,
    pos: [f64; 3],
    q: [f64; 4],
    pilot: Option<i32>,
}

fn shown(s: &Ship) -> Shown {
    Shown { wid: s.wid, id: s.id, kind: s.kind, pos: s.pos, q: s.q, pilot: s.pilot }
}

impl Shown {
    /// SHOW со сдвигом позиции на (dx, dz).
    fn msg(&self, dx: f64, dz: f64) -> Vec<u8> {
        let mut b = ship_pkt(1);
        b.i32(self.id).string(&kinds()[self.kind].name);
        b.f64(self.pos[0] + dx).f64(self.pos[1]).f64(self.pos[2] + dz);
        b.f32(self.q[0] as f32).f32(self.q[1] as f32).f32(self.q[2] as f32).f32(self.q[3] as f32);
        b.i32(self.pilot.unwrap_or(-1));
        b.take()
    }
    /// SHOW для зрителя в (x, z): образ корабля, ближайший к нему.
    fn msg_for(&self, x: f64, z: f64) -> Vec<u8> {
        self.msg(wrap::shift(self.wid, x, self.pos[0]), wrap::shift(self.wid, z, self.pos[2]))
    }
}

impl Shared {
    /// SHOW всем игрокам мира корабля (кроме except): в незамкнутом мире — один общий пакет, как раньше;
    /// в замкнутом мире планеты — каждому свой ближайший образ (docs/PLANETS-V3.md B.2).
    pub fn broadcast_ship(&self, v: &Shown, except: Option<i32>) {
        if wrap::period(v.wid).is_none() {
            return self.broadcast_world(v.wid, v.msg(0.0, 0.0), except);
        }
        let wid = v.wid;
        self.broadcast_with(except, |p| (p.wid == wid).then(|| v.msg_for(p.x, p.z)));
    }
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

/// Модуль want — в слот «отсек» корпуса вида kind (`/ship utility`). Номер слота; None — отсека нет.
fn set_utility(kind: usize, mods: &mut Vec<Option<String>>, want: &str) -> Option<usize> {
    let slots = hull_of(kind).slots;
    let i = slots.iter().position(|sl| *sl == Slot::Utility)?;
    if mods.len() < slots.len() {
        mods.resize(slots.len(), None);
    }
    mods[i] = Some(want.to_string());
    Some(i)
}

/// 13 DRILL_INFO: u8 есть бур, f32 дальность, f32 конус (°) — после STATS.
fn drill_info_msg(d: Option<(f64, f64)>) -> Vec<u8> {
    let (has, range) = d.map_or((0, 0.0), |d| (1, d.0));
    ship_pkt(13).u8(has).f32(range as f32).f32(crate::drill::CONE_DEG as f32).take()
}

/// Копия того, что нужно буру (drill.rs) о корабле пилота, — снимается под замком кораблей и сразу отпускается.
pub struct PilotSnap {
    pub id: i32,
    pub wid: usize,
    pub pos: [f64; 3],
    pub q: [f64; 4],
    /// половина длины корпуса (нос — pos + q·(0, 0, half_z))
    pub half_z: f64,
    pub drill: Option<(f64, f64)>,
    pub warp_charging: bool,
    pub pose_age: Duration,
}

impl Shared {
    /// Корабль, которым правит eid (в мире), — копия для бура.
    pub fn pilot_snap(&self, eid: i32) -> Option<PilotSnap> {
        let st = self.ships.lock().unwrap();
        let s = st.list.iter().find(|s| s.pilot == Some(eid) && s.state == State::World)?;
        Some(PilotSnap {
            id: s.id,
            wid: s.wid,
            pos: s.pos,
            q: s.q,
            half_z: kinds()[s.kind].half[2],
            drill: s.drill(),
            warp_charging: s.warp_charge.is_some(),
            pose_age: s.last_pose.elapsed(),
        })
    }
}

/// Поворот вектора кватернионом (для бура).
pub(crate) fn rotate(q: [f64; 4], v: [f64; 3]) -> [f64; 3] {
    rot(q, v)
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
        b.string(&m.id).string(&m.name).f64(m.pos[0]).f64(m.pos[1]).f64(m.pos[2]).f32(m.r as f32).i32(m.rgb as i32).u8(m.kind).string(&m.info);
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

/// Право на подкоманду /ship (проверяет main.rs): ангар, вызов, уборка, свои корабли — всем;
/// spawn/remove/tp — «ship»; урон, модули, выдача, список всех — «ship.admin».
pub fn ship_perm(args: &[&str]) -> Option<&'static str> {
    match args.first().copied().unwrap_or("") {
        // без аргументов — окно «Ангар» (docs/UI-V1.md §3)
        "" | "call" | "store" | "info" | "utility" => None,
        "list" if args.get(1).copied() != Some("all") => None,
        "list" | "hurt" | "fit" | "give" => Some("ship.admin"),
        _ => Some("ship"),
    }
}

impl Shared {
    /// eid всех, кто сейчас пилотирует корабль.
    pub fn pilot_eids(&self) -> std::collections::HashSet<i32> {
        self.ships.lock().unwrap().list.iter().filter_map(|s| s.pilot).collect()
    }
}

impl Shared {
    /// Пилот eid выходит из корабля (если летел): END ему, остальным — SHOW без пилота, сохранить.
    /// teleport — поставить его рядом с кораблём (при ближайшем пакете от него, Conn::ship_tick).
    pub fn ship_release(&self, eid: i32, why: &str, teleport: bool) {
        let (_wid, msg, charging, owner) = {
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
            // пилота нет — корабль стоит в каноническом образе (место выхода выше посчитано в образе пилота)
            st.list[i].pos[0] = wrap::canon(wid, st.list[i].pos[0]);
            st.list[i].pos[2] = wrap::canon(wid, st.list[i].pos[2]);
            let msg = shown(&st.list[i]);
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
        self.broadcast_ship(&msg, Some(eid));
        // корабль встал на новом месте — метка «Мой корабль» у владельца туда же
        if let Some(o) = owner {
            self.send_marks_to(&o);
        }
    }

    /// Метки игрока name (если онлайн) — заново (вызов/уборка/уничтожение его корабля).
    pub fn send_marks_to(&self, name: &str) {
        let who = self.players.lock().unwrap().values().find(|p| p.name.eq_ignore_ascii_case(name)).map(|p| (p.wid, p.x, p.z, p.tx.clone()));
        let Some((wid, x, z, tx)) = who else { return };
        let msg = marks_msg(&marks_near(marks_for(&self.ships.lock().unwrap(), name, wid), wid, x, z));
        send(&tx, msg);
    }

    /// Метки заново всем игрокам мира wid (после правки точек навигации).
    pub fn send_marks_world(&self, wid: usize) {
        let who: Vec<(String, f64, f64, _)> = self.players.lock().unwrap().values().filter(|p| p.wid == wid).map(|p| (p.name.clone(), p.x, p.z, p.tx.clone())).collect();
        let st = self.ships.lock().unwrap();
        for (name, x, z, tx) in who {
            send(&tx, marks_msg(&marks_near(marks_for(&st, &name, wid), wid, x, z)));
        }
    }

    /// Точку id убрали — у выбравших её цель снимается (NAV "").
    fn drop_nav_to(&self, id: &str) {
        let eids: Vec<i32> = {
            let mut st = self.ships.lock().unwrap();
            let e: Vec<i32> = st.nav.iter().filter(|(_, t)| t.eq_ignore_ascii_case(id)).map(|(e, _)| *e).collect();
            for x in &e {
                st.nav.remove(x);
            }
            e
        };
        let ps = self.players.lock().unwrap();
        for e in eids {
            if let Some(p) = ps.get(&e) {
                send(&p.tx, nav_msg(""));
            }
        }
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
        self.broadcast_with(None, |p| {
            let f = p.view(pos[0], pos[2]);
            if p.wid == wid { Some(explosion_msg(f.x(pos[0]), f.y(pos[1]), f.z(pos[2]))) } else { None }
        });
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

/// Щит не восстанавливается в заражённой зоне — только у корабля, что стоит в мире (в ангаре и после гибели
/// прежние мир и место ничего не значат).
fn in_zone(state: State, at_zone: bool) -> bool {
    state == State::World && at_zone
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
                let stale: Vec<i32> = st.list.iter().filter(|s| s.pilot.is_some() && s.last_pose.max(s.last_seen).elapsed() > POSE_TIMEOUT).filter_map(|s| s.pilot).collect();
                let mut regen = false;
                // заражённая зона башни ИИ: щит не восстанавливается (порядок замков ships → towers)
                let tw = sh.towers.lock().unwrap();
                for s in st.list.iter_mut().filter(|s| s.state != State::Destroyed) {
                    let sts = s.stats();
                    let zone = in_zone(s.state, crate::planet_world::planet_of(s.wid).is_some() && crate::towers::k_locked(&tw, s.wid, s.pos[0], s.pos[1], s.pos[2]).is_some());
                    if s.shield < sts.shield_max && !zone && s.last_damage.map_or(true, |t| t.elapsed() >= REGEN_DELAY) {
                        s.shield = (s.shield + sts.shield_regen).min(sts.shield_max);
                        regen = true;
                    }
                }
                drop(tw);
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
    Ok { wid: usize, show: Shown, feet: (f64, f64, f64), moved: f64, prev: [f64; 3] },
    Bad(Vec<u8>),
    /// мягкая стена у планеты (вход закрыт): CORRECT без штрафа
    Wall(Vec<u8>, &'static str),
    Ignore,
    Kick,
}

/// Итог проверки зарядки варпа (Conn::ship_tick).
enum Warp {
    Wait,
    Cancel(&'static str),
    Jump { wid: usize, jump: Vec<u8>, show: Shown, feet: (f64, f64, f64), yaw: f32, pitch: f32 },
}

impl Conn {
    fn is_op(&self) -> bool {
        self.sh.perms.lock().unwrap().is_op(&self.name)
    }

    /// Корабли мира → мне (вход, смена мира); old — мир, чьи корабли надо спрятать.
    pub fn ship_sync(&self, old: Option<usize>) {
        let (mx, _, mz) = self.cur_pos(); // до замка кораблей
        let st = self.sh.ships.lock().unwrap();
        for s in &st.list {
            if Some(s.wid) == old && s.wid != self.wid {
                self.send(hide_msg(s.id));
            }
        }
        for s in &st.list {
            if s.wid == self.wid && s.state == State::World {
                self.send(shown(s).msg_for(mx, mz));
            }
        }
    }

    /// Замкнутый мир: я ушёл из old в new — SHOW кораблей и метки, чей ближайший образ сменился
    /// (корабль под чужим пилотом шлётся при каждой его позе, но и его образ поправим сразу).
    pub fn rewrap_ships(&self, old: (f64, f64), new: (f64, f64)) {
        let wid = self.wid;
        let moved = |p: [f64; 3]| wrap::image_moved(wid, old, new, (p[0], p[2]));
        let marks = {
            let st = self.sh.ships.lock().unwrap();
            for s in &st.list {
                if s.wid == wid && s.state == State::World && s.pilot != Some(self.eid) && moved(s.pos) {
                    self.send(shown(s).msg_for(new.0, new.1));
                }
            }
            let v = marks_for(&st, &self.name, wid);
            v.iter().any(|m| moved(m.pos)).then(|| marks_msg(&marks_near(v, wid, new.0, new.1)))
        };
        if let Some(m) = marks {
            self.send(m);
        }
    }

    /// Метки навигации мне (вход, смена мира).
    pub fn send_marks(&self) {
        let (mx, _, mz) = self.cur_pos();
        let msg = marks_msg(&marks_near(marks_for(&self.sh.ships.lock().unwrap(), &self.name, self.wid), self.wid, mx, mz));
        self.send(msg);
        // заражённые зоны башен ИИ (MC189|Zone ZONES): вход и смена мира
        if crate::planet_world::planet_of(self.wid).is_some() {
            let z = crate::towers::zones_msg(&self.sh, self.wid);
            self.send(z);
        }
        // горящие лучи буров (BEAM шлётся только при смене) — новому зрителю космоса
        if self.wid == crate::SPACE {
            for b in crate::drill::beams_snapshot() {
                self.send(b);
            }
        }
    }

    /// После каждого пакета: если пилота вывели (таймаут, удаление корабля, провалы проверок) — телепорт к кораблю;
    /// если зарядка варпа закончилась — прыжок.
    pub fn ship_tick(&mut self) {
        self.transit_tick();
        if self.ship.is_none() {
            self.drill_tick(); // вышли из корабля — бур гаснет (трещины сброс)
            return;
        }
        let nav = self.skill_level("navigation");
        let (still, tp, warp) = {
            let mut st = self.sh.ships.lock().unwrap();
            let still = st.list.iter().any(|s| s.pilot == Some(self.eid));
            let tp = st.pending_tp.remove(&self.eid);
            let warp = if still { self.warp_due(&mut st, nav) } else { Warp::Wait };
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
                let _ = wid;
                self.sh.broadcast_ship(&show, Some(self.eid));
                // игрок — на место пилота, окно и столбцы — заново
                self.teleport_world_ex(feet.0, feet.1, feet.2, yaw, pitch, true);
                self.msg("§bВарп-прыжок");
                self.sh.add_xp(self.eid, "navigation", 40); // навигация: 40 опыта за прыжок
                // прыжок кончился у самой модели планеты — вход сразу (скорость подлёта — по носу)
                let nose = rot(show.q, [0.0, 0.0, 1.0]);
                self.planet_trigger(sub(show.pos, nose), show.pos);
            }
        }
        self.drill_tick(); // бур корабля (drill.rs): на каждом пакете пилота (поза 20 Гц)
    }

    /// Зарядка варпа моего корабля закончилась? Тогда перенос корабля к цели (под замком кораблей).
    fn warp_due(&self, st: &mut Ships, nav: u32) -> Warp {
        let Some(i) = st.list.iter().position(|s| s.pilot == Some(self.eid)) else { return Warp::Wait };
        let Some(t0) = st.list[i].warp_charge else { return Warp::Wait };
        let sts = pilot_stats(st.list[i].stats(), 1, nav); // навигация: зарядка и перезарядка короче
        if t0.elapsed().as_secs_f64() < sts.warp_charge {
            return Warp::Wait;
        }
        st.list[i].warp_charge = None;
        let target = st.nav.get(&self.eid).cloned().unwrap_or_default();
        let wid = st.list[i].wid;
        // цели — в образе, ближайшем к кораблю (замкнутый мир планеты)
        let marks = marks_near(marks_for(st, &self.name, wid), wid, st.list[i].pos[0], st.list[i].pos[2]);
        let own = format!("ship{}", st.list[i].id);
        // цель пропала (убрали точку, корабль) — прыжок по носу
        let m = marks.iter().find(|m| !target.is_empty() && m.id == target && m.id != own);
        let (from, kind) = (st.list[i].pos, st.list[i].kind);
        let nose = rot(st.list[i].q, [0.0, 0.0, 1.0]);
        let bodies = if wid == SPACE { space_bodies() } else { Vec::new() };
        let (dir, len) = match warp_path(from, nose, m, &bodies) {
            Ok(v) => v,
            Err(why) => return Warp::Cancel(why),
        };
        let q = look_q(dir);
        // место прибытия занято блоками — назад по пути шагами по 64
        let dest = {
            let w = self.sh.worlds[wid].lock().unwrap();
            (0..=WARP_BACK_TRIES)
                .map(|k| len - k as f64 * WARP_BACK_STEP)
                .take_while(|t| *t >= 1.0)
                .map(|t| along(from, dir, t))
                .find(|p| !box_hits_blocks(&w, kind, *p, q))
        };
        let Some(dest) = dest else { return Warp::Cancel("Некуда прыгнуть") };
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
        let w = Warp::Jump { wid: s.wid, jump: pose_msg(10, None, s), show: shown(s), feet: (sw[0], sw[1] - EYE, sw[2]), yaw, pitch };
        let to = m.map_or("носу".to_string(), |m| m.id.clone());
        let dist = dot(sub(dest, from), sub(dest, from)).sqrt();
        println!("{}: мини-варп корабля {} по {to}: {dist:.0} блоков → ({:.0} {:.0} {:.0})", self.name, s.id, dest[0], dest[1], dest[2]);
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
            6 => {
                // DRILL: u8 вкл, f32 dx, dy, dz — направление луча в системе корабля (нос +Z)
                let on = r.u8()? != 0;
                let d = [r.f32()? as f64, r.f32()? as f64, r.f32()? as f64];
                self.drill_packet(on, d);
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

    /// /nav [цель] — без аргумента окно навигатора у клиента (MC189|Ui NATIVE "navigator", docs/UI-V1.md §4);
    /// список в чат больше не пишется.
    pub fn nav_command(&mut self, args: &[&str]) {
        if args.is_empty() {
            return self.send(crate::ui::native_msg("navigator"));
        }
        self.set_nav(&args.join(" "), true);
    }

    /// /point — точки навигации (право navpoint, проверяет main.rs):
    /// add <id> [радиус] [вид 0-4] <название…> | remove <id> | move <id> | info <id> <текст…> | color <id> <RRGGBB> | list.
    pub fn point_command(&mut self, args: &[&str]) {
        use crate::navpoints::{default_rgb, parse_rgb, points, valid_id, NavPoint};
        const KINDS: [&str; 5] = ["солнце", "планета", "станция", "корабль", "точка"];
        let usage = "§c/point add <id> [радиус] [вид 0-4] <название…> | remove <id> | move <id> | info <id> <текст…> | color <id> <RRGGBB> | list";
        let sub = args.first().copied().unwrap_or("");
        if sub == "list" {
            let lines: Vec<String> = points()
                .lock()
                .unwrap()
                .list
                .iter()
                .map(|p| {
                    format!("§7{} §f{}§7 — {}, мир {}, ({:.0} {:.0} {:.0}), радиус {:.0}, #{:06X}{}", p.id, p.title, KINDS[p.kind.min(4) as usize], p.world,
                        p.pos[0], p.pos[1], p.pos[2], p.radius, p.rgb, if p.info.is_empty() { String::new() } else { format!(": {}", p.info) })
                })
                .collect();
            self.msg(&format!("§7Точек навигации: {}", lines.len()));
            for l in lines {
                self.msg(&l);
            }
            return;
        }
        let Some(id) = args.get(1).copied() else { return self.msg(usage) };
        let (x, y, z) = self.cur_pos();
        // замкнутый мир планеты: точка хранится канонически (каждому игроку — ближайший образ, marks_near)
        let (x, z) = (wrap::canon(self.wid, x), wrap::canon(self.wid, z));
        let here = [x, y, z];
        // итог: (сообщение, миры, где разослать метки)
        let res: Result<(String, Vec<usize>), String> = match sub {
            "add" => {
                if !valid_id(id) {
                    Err("§cid — латиница, цифры, _ (до 32), не ship<N>".into())
                } else {
                    let mut rest = &args[2..];
                    let mut radius = 0.0;
                    let mut kind = 4u8;
                    if let Some(r) = rest.first().and_then(|a| a.parse::<f64>().ok()).filter(|r| r.is_finite() && *r >= 0.0) {
                        radius = r;
                        rest = &rest[1..];
                        if let Some(k) = rest.first().and_then(|a| a.parse::<u8>().ok()).filter(|k| *k <= 4) {
                            kind = k;
                            rest = &rest[1..];
                        }
                    }
                    let title = rest.join(" ");
                    if title.is_empty() {
                        Err(usage.into())
                    } else if title.chars().count() > 64 {
                        Err("§cНазвание — до 64 символов".into())
                    } else {
                        let mut np = points().lock().unwrap();
                        if np.get(id).is_some() {
                            Err(format!("§cТочка {id} уже есть"))
                        } else {
                            np.list.push(NavPoint { id: id.into(), title: title.clone(), world: self.wid, pos: here, radius, rgb: default_rgb(kind), kind, info: String::new() });
                            np.save();
                            Ok((format!("§aТочка {id} «{title}» ({}) добавлена: ({x:.0} {y:.0} {z:.0}), радиус {radius:.0}", KINDS[kind as usize]), vec![self.wid]))
                        }
                    }
                }
            }
            "remove" | "rm" => {
                let mut np = points().lock().unwrap();
                match np.list.iter().position(|p| p.id.eq_ignore_ascii_case(id)) {
                    None => Err(format!("§cНет точки {id}")),
                    Some(i) => {
                        let p = np.list.remove(i);
                        np.save();
                        Ok((format!("§aТочка {} убрана", p.id), vec![p.world]))
                    }
                }
            }
            "move" => {
                let mut np = points().lock().unwrap();
                let wid = self.wid;
                let r = match np.get_mut(id) {
                    None => Err(format!("§cНет точки {id}")),
                    Some(p) => {
                        let old = p.world;
                        p.world = wid;
                        p.pos = here;
                        Ok((format!("§aТочка {} перенесена: ({x:.0} {y:.0} {z:.0})", p.id), if old == wid { vec![wid] } else { vec![old, wid] }))
                    }
                };
                if r.is_ok() {
                    np.save();
                }
                r
            }
            "info" => {
                let text = args[2..].join(" ");
                let mut np = points().lock().unwrap();
                let r = match np.get_mut(id) {
                    None => Err(format!("§cНет точки {id}")),
                    Some(_) if text.chars().count() > 512 => Err("§cОписание — до 512 символов".into()),
                    Some(p) => {
                        p.info = text;
                        Ok((format!("§aОписание точки {} обновлено", p.id), vec![p.world]))
                    }
                };
                if r.is_ok() {
                    np.save();
                }
                r
            }
            "color" => {
                let rgb = args.get(2).and_then(|c| parse_rgb(c));
                let mut np = points().lock().unwrap();
                let r = match (np.get_mut(id), rgb) {
                    (None, _) => Err(format!("§cНет точки {id}")),
                    (_, None) => Err("§c/point color <id> <RRGGBB>".into()),
                    (Some(p), Some(c)) => {
                        p.rgb = c;
                        Ok((format!("§aЦвет точки {}: #{c:06X}", p.id), vec![p.world]))
                    }
                };
                if r.is_ok() {
                    np.save();
                }
                r
            }
            _ => Err(usage.into()),
        };
        match res {
            Err(m) => self.msg(&m),
            Ok((m, worlds)) => {
                if sub == "remove" || sub == "rm" {
                    self.sh.drop_nav_to(id);
                }
                for w in worlds {
                    self.sh.send_marks_world(w);
                }
                println!("{}: /point {}", self.name, args.join(" "));
                self.msg(&m);
            }
        }
    }

    /// WARP от клиента: начать зарядку мини-варпа (к цели или по носу; если уже заряжается — отменить).
    fn ship_warp(&mut self) {
        let Some(id) = self.ship else { return self.send(warp_cancel_msg("Ты не в корабле")) };
        let charge_mult = crate::skills::warp_charge_mult(self.skill_level("navigation"));
        let transit = self.transit.is_some();
        let res: Result<f64, String> = {
            let mut st = self.sh.ships.lock().unwrap();
            match st.get_mut(id).filter(|s| s.pilot == Some(self.eid)) {
                None => Err("Ты не в корабле".into()),
                Some(s) if s.warp_charge.is_some() => {
                    s.warp_charge = None;
                    Err("Варп отменён".into())
                }
                Some(s) => {
                    let sts = s.stats();
                    if transit {
                        Err("Идёт переход — варп недоступен".into())
                    } else if sts.warp_charge <= 0.0 {
                        Err("Нет варп-привода".into())
                    } else if s.wid != SPACE {
                        Err("Варп — только в космосе".into())
                    } else if s.in_combat() {
                        Err("В бою варп недоступен".into())
                    } else if s.warp_left() > 0.0 {
                        Err(format!("Перезарядка, ещё {:.0} с", s.warp_left().ceil()))
                    } else {
                        s.warp_charge = Some(Instant::now());
                        Ok(sts.warp_charge * charge_mult) // навигация: зарядка быстрее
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
        let (pil, nav) = (self.skill_level("piloting"), self.skill_level("navigation"));
        let res: Result<(Vec<u8>, Vec<u8>, Vec<u8>, Vec<u8>), &str> = {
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
                    // замкнутый мир: корабль — в образ рядом с пилотом (START и все позы дальше — в его координатах)
                    s.pos[0] = wrap::near(s.wid, eye[0], s.pos[0]);
                    s.pos[2] = wrap::near(s.wid, eye[2], s.pos[2]);
                    Ok((pose_msg(3, Some(s.id), s), stats_msg(&pilot_stats(s.stats(), pil, nav)), status_msg(s), drill_info_msg(s.drill())))
                }
            }
        };
        match res {
            Err(m) => self.msg(m),
            Ok((start, stats, status, drill)) => {
                self.ship = Some(id);
                self.send(start);
                self.send(stats);
                self.send(drill); // DRILL_INFO — после STATS (старый клиент операцию 13 пропускает)
                self.send(status);
                let show = {
                    let st = self.sh.ships.lock().unwrap();
                    st.get(id).map(shown)
                };
                if let Some(show) = show {
                    self.sh.broadcast_ship(&show, Some(self.eid));
                }
            }
        }
    }

    /// POSE: проверки как VesselMath.check; принятая поза — в корабль, игрока на место пилота, остальным SHOW.
    fn ship_pose(&mut self, p: [f64; 3], q: [f64; 4]) {
        let Some(id) = self.ship else { return };
        if self.transit.is_some() {
            return; // идёт вход или выход (docs/PLANETS-V3.md E.2): корабль стоит, позы не принимаются
        }
        let eid = self.eid;
        // форсаж с бонусом пилотирования — так же, как в STATS у клиента
        let boost_mult = crate::skills::speed_mult(self.skill_level("piloting"));
        let verdict = {
            let mut st = self.sh.ships.lock().unwrap();
            match st.list.iter_mut().find(|s| s.id == id && s.pilot == Some(eid)) {
                None => Pose::Ignore,
                Some(s) => {
                    let now = Instant::now();
                    s.last_seen = now;
                    let el = s.last_pose.elapsed();
                    if el < Duration::from_millis(25) {
                        Pose::Ignore // чаще 40 Гц — отбрасываем (лишняя работа; скорость проверяет запас хода)
                    } else {
                        let boost = s.stats().boost * boost_mult; // форсаж — из двигателя (Stats) и навыка, не из таблицы видов
                        let nq = normalize(q);
                        let qlen = (q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3]).sqrt();
                        let dist = ((p[0] - s.pos[0]).powi(2) + (p[1] - s.pos[1]).powi(2) + (p[2] - s.pos[2]).powi(2)).sqrt();
                        let ok = p.iter().all(|v| v.is_finite() && v.abs() < 3.0e7)
                            && q.iter().all(|v| v.is_finite())
                            && (0.5..=1.5).contains(&qlen)
                            && (MIN_Y as f64..=MAX_Y as f64 + 1.0).contains(&p[1])
                            && nq.is_some_and(|n| s.turn.allow_slack(now, TURN_RATE, angle_between(n, s.q), TURN_SLACK))
                            && s.budget.allow(now, boost * 1.3, dist);
                        let wall = if ok { planet_wall(s, p) } else { None };
                        if let Some(why) = wall {
                            Pose::Wall(pose_msg(5, None, s), why)
                        } else if ok {
                            let prev = s.pos;
                            s.pos = p;
                            s.q = nq.unwrap();
                            s.last_pose = now;
                            s.strikes = s.strikes.saturating_sub(1); // штрафы гаснут на верных позах
                            let sw = seat_world(s);
                            Pose::Ok { wid: s.wid, show: shown(s), feet: (sw[0], sw[1] - EYE, sw[2]), moved: dist, prev }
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
            Pose::Wall(m, why) => {
                self.send(m);
                if self.planet_wall_at.map_or(true, |t| t.elapsed() >= Duration::from_secs(3)) {
                    self.planet_wall_at = Some(Instant::now());
                    self.msg(why);
                }
            }
            Pose::Kick => {
                self.sh.ship_release(eid, "§cСлишком много неверных поз — автовыход", true);
                self.ship_tick();
            }
            Pose::Ok { wid, show, feet, moved, prev } => {
                let _ = wid;
                self.sh.broadcast_ship(&show, Some(eid));
                let _ = moved;
                self.sh.pilot_moved(eid, [feet.0, feet.1, feet.2]); // пилотирование: смещение раз в секунду
                // игрок сидит на месте пилота: другие видят его там, окно по высоте сдвигается как при ходьбе
                self.moved(Some(feet), None);
                // вход на планету или выход на орбиту (docs/PLANETS-V3.md E.2)
                self.planet_trigger(prev, show.pos);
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
            "" => self.ui_open("hangar"),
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
                    let show = shown(&s);
                    st.list.push(s);
                    st.save_world(self.wid);
                    (id, show)
                };
                self.sh.broadcast_ship(&show, None);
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
                                let d = |s: &Ship| wrap::delta(s.wid, s.pos[0], me.0).powi(2) + (s.pos[1] - me.1).powi(2) + wrap::delta(s.wid, s.pos[2], me.2).powi(2);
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
                let res: Result<(Option<usize>, Shown, Option<String>), String> = {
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
                            if old_wid != wid {
                                s.wgen += 1;
                            }
                            s.wid = wid;
                            s.pos = pos;
                            s.q = q;
                            s.state = State::World;
                            s.warp_charge = None;
                            s.strikes = 0;
                            let show = shown(s);
                            let owner = s.owner.clone();
                            st.save_moved(old_wid, wid);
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
                        self.sh.broadcast_ship(&show, None);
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
                                let d = |s: &Ship| wrap::delta(s.wid, s.pos[0], me.0).powi(2) + (s.pos[1] - me.1).powi(2) + wrap::delta(s.wid, s.pos[2], me.2).powi(2);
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
            "utility" => {
                // пока трюма нет: игрок сам меняет модуль отсека своего корабля (бур ↔ трюм), не в полёте, бесплатно
                let want = match args.get(1).map(|a| a.to_lowercase()) {
                    Some(a) if a == "drill" || a == "бур" => "drill_1",
                    Some(a) if a == "cargo" || a == "трюм" => "cargo_1",
                    _ => return self.msg("§c/ship utility drill|cargo [id] — бур или трюм в отсек"),
                };
                let id = match self.my_ship(args.get(2).copied()) {
                    Ok(id) => id,
                    Err(e) => return self.msg(&e),
                };
                let res: Result<String, String> = {
                    let mut st = self.sh.ships.lock().unwrap();
                    let Some(s) = st.get_mut(id) else { return self.msg("§cТакого корабля нет") };
                    if s.pilot.is_some() {
                        Err("§cНа корабле кто-то летит — сначала выйди (F)".into())
                    } else if s.state == State::Destroyed {
                        Err("§cКорабль уничтожен".into())
                    } else {
                        match set_utility(s.kind, &mut s.mods, want) {
                        None => Err("§cУ корпуса нет отсека".into()),
                        Some(_) => {
                            s.clamp();
                            let wid = s.wid;
                            st.save_world(wid);
                            let m = shipmods::get(want).map_or(want, |m| m.title);
                            Ok(format!("§aКорабль {id}: в отсеке — {m}{}", if want == "drill_1" { ". В корабле зажми ЛКМ — бур" } else { "" }))
                        }
                        }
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
                        format!("§7Скорость {}, форсаж {} {}, поворот ×{}; варп: {}", sts.speed, sts.boost, speed_unit(s.wid), sts.turn_mul,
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
                                crate::world_name(s.wid),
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
                    // другой мир — сразу к кораблю (столбцы один раз)
                    self.go_world(wid, (x, y, z, 0.0, 0.0));
                    return;
                }
                // замкнутый мир: к ближайшему образу корабля
                let (x, z) = self.near_me(x, z);
                self.teleport_world(x, y, z, 0.0, 0.0);
            }
            _ => {
                self.msg("§c/ship — ангар; /ship call [id] | store [id] | info [id] | list | utility drill|cargo [id]");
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

// ---- вход на планету и выход на орбиту (docs/PLANETS-V3.md D.4, E; математика и протокол — planet_transit.rs) ----

/// Точка расширения: может ли корабль сесть на планету rank (v1 — всегда; потом — «корабль не допущен»).
fn can_land(_s: &Ship, _rank: usize) -> Result<(), &'static str> {
    Ok(())
}

/// Мягкая стена у модели планеты: вход закрыт (`MC189_PLANETS=off` или `can_land`), а новая поза глубже 300 и ближе
/// к поверхности, чем прежняя → Some(причина). Отлетать от планеты можно всегда.
fn planet_wall(s: &Ship, p: [f64; 3]) -> Option<&'static str> {
    if s.wid != SPACE {
        return None;
    }
    let (rank, sn) = pt::nearest(p)?;
    if sn > pt::TRIGGER {
        return None;
    }
    let why = if !pt::enabled() { "§eВход на планеты закрыт" } else { can_land(s, rank).err()? };
    let b = crate::space::planets().nth(rank)?;
    let so = crate::space::shell_dist(b, s.pos[0], s.pos[1], s.pos[2]);
    (sn < so).then_some(why)
}

impl Conn {
    /// После принятой позы пилота (и после варп-прыжка): вход в мир планеты (космос, s ≤ 300) или выход на орбиту
    /// (мир планеты, y ≥ Y_OUT). prev — прошлая позиция (скорость подлёта задаёт курс в мире планеты).
    fn planet_trigger(&mut self, prev: [f64; 3], pos: [f64; 3]) {
        if self.transit.is_some() || self.planet_cd.is_some_and(|t| Instant::now() < t) {
            return;
        }
        let Some(id) = self.ship else { return };
        let (dir, rank) = if self.wid == SPACE {
            if !pt::enabled() {
                return;
            }
            match pt::nearest(pos) {
                Some((r, s)) if s <= pt::TRIGGER => (Dir::In, r),
                _ => return,
            }
        } else if let Some(r) = planet_world::planet_of(self.wid) {
            if !(pos[1] >= planet_world::get(r).y_out() as f64) {
                return;
            }
            (Dir::Out, r)
        } else {
            return;
        };
        let (kind, charging) = {
            let mut st = self.sh.ships.lock().unwrap();
            let Some(s) = st.list.iter_mut().find(|s| s.id == id && s.pilot == Some(self.eid) && s.state == State::World) else { return };
            if dir == Dir::In && can_land(s, rank).is_err() {
                return;
            }
            s.last_pose = Instant::now();
            s.strikes = 0;
            (s.kind, s.warp_charge.take().is_some())
        };
        let what = if dir == Dir::In { "Вход в атмосферу" } else { "Выход на орбиту" };
        if charging {
            self.send(warp_cancel_msg(what));
        }
        let dest = match dir {
            Dir::In => {
                // (X, Y_IN, Z); там постройка (башня выше Y_IN) — выше, пока коробка корабля не свободна (как у выхода)
                let (p, nose) = pt::entry_pose(rank, pos, sub(pos, prev));
                let q = look_q(nose);
                let w = self.sh.worlds[planet_world::planet_wid(rank)].lock().unwrap();
                (free_entry(&w, kind, p, q, planet_world::get(rank).y_out() as f64), q)
            }
            Dir::Out => {
                // над тем же местом модели на s = 500, нос от планеты; занято блоками — наружу по 64 до 20 раз
                let (p0, n) = pt::exit_pose(rank, pos[0], pos[2]);
                let q = look_q(n);
                let w = self.sh.worlds[SPACE].lock().unwrap();
                let p = (0..=pt::OUT_TRIES).map(|k| along(p0, n, k as f64 * pt::OUT_STEP)).find(|p| !box_hits_blocks(&w, kind, *p, q));
                (p.unwrap_or_else(|| along(p0, n, pt::OUT_TRIES as f64 * pt::OUT_STEP)), q)
            }
        };
        let name = planet_world::get(rank).name;
        println!("{}: {} — {name}, корабль {id} → ({:.0} {:.0} {:.0}){}", self.name, what.to_lowercase(), dest.0[0], dest.0[1], dest.0[2],
            if self.planet_client { ", клиент v3" } else { "" });
        let t = Transit { dir, rank, ship: id, t0: Instant::now(), ready: false, dest };
        if self.planet_client {
            // клиент v3 играет анимацию и ответит READY; до тех пор корабль стоит (E.5)
            let look = match dir {
                Dir::In => pt::body(rank).0,
                Dir::Out => [pos[0], pos[1] + 1000.0, pos[2]],
            };
            self.send(pt::start_msg(&t, look));
            self.transit = Some(t);
        } else {
            // старый клиент (E.6): сразу смена мира, корабль — WARP_JUMP
            self.msg(&format!("§b{what}: {name}"));
            self.planet_switch(t);
        }
    }

    /// Идущий переход (клиент v3): корабль потерян (выход, смерть, уничтожение, смена мира командой) — ABORT;
    /// пора (READY или срок вышел) — смена мира. Иначе корабль просто стоит (нет таймаута поз).
    fn transit_tick(&mut self) {
        let Some(t) = self.transit.as_ref() else { return };
        let (ship, due) = (t.ship, t.due(Instant::now()));
        let alive = self.ship == Some(ship) && {
            let mut st = self.sh.ships.lock().unwrap();
            match st.list.iter_mut().find(|s| s.id == ship && s.pilot == Some(self.eid) && s.state == State::World) {
                Some(s) => {
                    s.last_pose = Instant::now();
                    true
                }
                None => false,
            }
        };
        if !alive {
            self.transit = None;
            self.planet_cd = Some(Instant::now() + pt::COOLDOWN);
            return self.send(pt::abort_msg("Переход отменён"));
        }
        if due {
            let t = self.transit.take().unwrap();
            self.planet_switch(t);
        }
    }

    /// MC189|PlanetC от клиента: 1 READY — экран закрыт.
    pub fn on_planet_packet(&mut self, d: &[u8]) {
        if d.first() == Some(&1) {
            if let Some(t) = self.transit.as_mut() {
                t.ready = true;
            }
        }
    }

    /// Смена мира кораблём (E.5 шаг 3): корабль — в новый мир (оба ships.json), HIDE зрителям старого мира (не пилоту),
    /// пилот — общей частью смены мира с ENV и COMMIT (v3) или WARP_JUMP (старый клиент) перед телепортом, SHOW
    /// зрителям нового, ARRIVED (v3). Перезарядка входа и выхода — 3 с.
    fn planet_switch(&mut self, t: Transit) {
        let nw = match t.dir {
            Dir::In => planet_world::planet_wid(t.rank),
            Dir::Out => SPACE,
        };
        let (pos, q) = t.dest;
        let moved = {
            let mut st = self.sh.ships.lock().unwrap();
            let me = self.eid;
            let r = st.list.iter_mut().find(|s| s.id == t.ship && s.pilot == Some(me) && s.state == State::World).map(|s| {
                let old = s.wid;
                if old != nw {
                    s.wgen += 1;
                }
                s.wid = nw;
                s.pos = pos;
                s.q = q;
                s.last_pose = Instant::now();
                s.strikes = 0;
                s.warp_charge = None;
                let sw = seat_world(s);
                let f = rot(q, [0.0, 0.0, 1.0]);
                let yaw = (-f[0]).atan2(f[2]).to_degrees() as f32;
                let pitch = (-f[1].clamp(-1.0, 1.0).asin()).to_degrees() as f32;
                (old, shown(s), (sw[0], sw[1] - EYE, sw[2]), yaw, pitch, pose_msg(10, None, s))
            });
            if let Some((old, ..)) = &r {
                st.save_moved(*old, nw);
            }
            r
        };
        let Some((old, show, feet, yaw, pitch, jump)) = moved else {
            self.planet_cd = Some(Instant::now() + pt::COOLDOWN);
            if self.planet_client {
                self.send(pt::abort_msg("Корабля нет"));
            }
            return;
        };
        self.sh.broadcast_world(old, hide_msg(t.ship), Some(self.eid));
        let pre = if self.planet_client { vec![pt::commit_msg(pos, q)] } else { vec![jump] };
        self.world_change_ex(nw, (feet.0, feet.1, feet.2, yaw, pitch), pre);
        self.sh.broadcast_ship(&show, Some(self.eid));
        if self.planet_client {
            self.send_after_view(pt::arrived_msg()); // после ближних столбцов нового мира (они идут в фоне)
        }
        self.planet_cd = Some(Instant::now() + pt::COOLDOWN); // перезарядка — от прибытия
    }
}

// ---- окно «Ангар» (docs/UI-V1.md §3; протокол окон — ui.rs) ----

/// Кто смотрит ангар: ник, eid, мир и место.
pub struct Viewer {
    pub name: String,
    pub eid: i32,
    pub wid: usize,
    pub pos: [f64; 3],
}

fn world_title(wid: usize) -> &'static str {
    match crate::world_name(wid) {
        "космос" => "Космос",
        "мир построек" => "Мир построек",
        _ => "Земля",
    }
}

/// Первая буква заглавная («двигатель» → «Двигатель»).
fn cap_first(s: &str) -> String {
    let mut c = s.chars();
    c.next().map_or(String::new(), |f| f.to_uppercase().chain(c).collect())
}

/// Состояние корабля для строки списка: «В мире · 420 км» / «В ангаре» / «Уничтожен · ещё N с» / «Летит: ник».
fn hangar_state(s: &Ship, me: &Viewer, pilots: &HashMap<i32, String>) -> String {
    match s.state {
        State::World => match s.pilot {
            Some(p) => format!("Летит: {}", pilots.get(&p).map_or("?", |n| n.as_str())),
            None if s.wid == me.wid => {
                let d = [wrap::delta(s.wid, s.pos[0], me.pos[0]), s.pos[1] - me.pos[1], wrap::delta(s.wid, s.pos[2], me.pos[2])];
                format!("В мире · {}", fmt_dist(dot(d, d).sqrt(), me.wid))
            }
            None => format!("В мире · {}", world_title(s.wid)),
        },
        State::Hangar => "В ангаре".into(),
        State::Destroyed => match (s.destroyed_at + RESPAWN_SECS).saturating_sub(unix_now()) {
            0 => "Уничтожен · можно вызвать".into(),
            left => format!("Уничтожен · ещё {left} с"),
        },
    }
}

/// Можно ли вызвать (те же правила, что у /ship call): сам не пилот, никто не летит, восстановление прошло.
fn can_call(s: &Ship, i_pilot: bool) -> bool {
    !i_pilot && s.pilot.is_none() && (s.state != State::Destroyed || s.destroyed_at + RESPAWN_SECS <= unix_now())
}

/// JSON окна «Ангар» для игрока me: свои корабли (оператору тоже только свои), выбранный — selected
/// (нет в списке — первый). pilots — eid → ник (для «Летит: ник»).
pub fn hangar_window(st: &Ships, me: &Viewer, selected: &str, pilots: &HashMap<i32, String>) -> Value {
    let mine: Vec<&Ship> = st.list.iter().filter(|s| s.owned_by(&me.name)).collect();
    let i_pilot = st.list.iter().any(|s| s.pilot == Some(me.eid));
    let items: Vec<Value> = mine
        .iter()
        .map(|s| {
            let sts = s.stats();
            let pct = if sts.hull_max > 0.0 { (s.hull.max(0.0) / sts.hull_max * 100.0).round() } else { 0.0 };
            let color = match s.state {
                State::World if s.pilot.is_some() => "#FFD060",
                State::World => "#9FB4FF",
                State::Hangar => "#FFFFFF",
                State::Destroyed => "#E04848",
            };
            json!({"key": format!("ship{}", s.id), "icon": "ship", "title": format!("Корабль {}", s.id),
                "sub": hangar_state(s, me, pilots), "right": format!("{pct:.0}%"), "color": color, "dim": s.state == State::Destroyed})
        })
        .collect();
    let sel = mine.iter().find(|s| format!("ship{}", s.id) == selected).or(mine.first()).copied();
    let mut v = json!({
        "id": "hangar", "type": "list", "title": "АНГАР", "subtitle": format!("Кораблей: {}", mine.len()),
        "items": items,
        "selected": sel.map_or(String::new(), |s| format!("ship{}", s.id)),
        "empty": "Кораблей нет. Стартовый корабль выдаётся при первом входе",
        "hint": "H — ангар · ↑/↓ — выбор · Enter — вызвать · Esc — закрыть",
    });
    let close = json!({"id": "close", "label": "Закрыть", "style": "normal", "enabled": true});
    let Some(s) = sel else {
        v["buttons"] = json!([close]);
        return v;
    };
    let h = hull_of(s.kind);
    let sts = s.stats();
    let unit = speed_unit(me.wid);
    let mut rows = vec![json!(["Состояние", hangar_state(s, me, pilots)])];
    if s.state == State::World {
        rows.push(json!(["Место", format!("{} · {:.0} {:.0} {:.0}", world_title(s.wid), s.pos[0], s.pos[1], s.pos[2])]));
    }
    rows.push(json!(["Скорость", format!("{} {unit} · форсаж {}", sts.speed, sts.boost)]));
    rows.push(json!(["Поворот", format!("×{:.1}", sts.turn_mul)]));
    let warp = if sts.warp_charge <= 0.0 {
        "нет привода".to_string()
    } else if s.warp_left() > 0.0 {
        format!("перезарядка, ещё {:.0} с", s.warp_left().ceil())
    } else {
        format!("зарядка {} с · перезарядка {} с", sts.warp_charge, sts.warp_cooldown)
    };
    rows.push(json!(["Варп", warp]));
    let slots: Vec<Value> = h
        .slots
        .iter()
        .enumerate()
        .map(|(i, slot)| match s.mods.get(i).and_then(|m| m.as_deref()).and_then(shipmods::get) {
            Some(m) => json!({"label": cap_first(slot.title()), "value": m.title, "dim": false}),
            None => json!({"label": cap_first(slot.title()), "value": "— пусто —", "dim": true}),
        })
        .collect();
    let in_world = s.state == State::World;
    v["detail"] = json!({
        "title": kinds()[s.kind].title, "subtitle": format!("{} · {}", h.class, h.role),
        "rows": rows,
        "bars": [
            {"label": "Корпус", "value": s.hull.max(0.0).round(), "max": sts.hull_max, "color": "#E04848"},
            {"label": "Щит", "value": s.shield.max(0.0).round(), "max": sts.shield_max, "color": "#48A8E8"},
        ],
        "slots": slots,
    });
    if s.in_combat() {
        v["detail"]["text"] = json!("В бою: варп недоступен");
    }
    v["buttons"] = json!([
        {"id": "call", "label": "Вызвать", "style": "primary", "enabled": can_call(s, i_pilot)},
        {"id": "store", "label": "Убрать в ангар", "style": "normal", "enabled": in_world && s.pilot.is_none()},
        // метки кораблей есть только в мире космоса — маршрут к кораблю, стоящему в том же мире
        {"id": "route", "label": "Маршрут к кораблю", "style": "normal", "enabled": in_world && s.wid == me.wid && me.wid == SPACE},
        close,
    ]);
    v
}

impl Shared {
    /// Окно «Ангар» игрока eid (None — игрока нет).
    pub fn hangar_json(&self, eid: i32, selected: &str) -> Option<Value> {
        let (me, pilots) = {
            let ps = self.players.lock().unwrap();
            let p = ps.get(&eid)?;
            let me = Viewer { name: p.name.clone(), eid, wid: p.wid, pos: [p.x, p.y, p.z] };
            (me, ps.iter().map(|(e, p)| (*e, p.name.clone())).collect::<HashMap<i32, String>>())
        };
        Some(hangar_window(&self.ships.lock().unwrap(), &me, selected, &pilots))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Пачка поз после задержки сервера (полёт на форсаже 1.5 блока за тик, сервер стоял 400 мс, потом позы
    /// приходят разом и следом — каждые 50 мс): ни одного отказа. Раньше — откат на каждую такую задержку.
    /// Быстрее форсажа ×1.3 долго не пролететь.
    #[test]
    fn pose_budget_accepts_burst_after_stall() {
        let t0 = Instant::now();
        let ms = |m: u64| t0 + Duration::from_millis(m);
        let rate = 30.0 * 1.3;
        let mut b = PoseBudget::new(t0);
        let mut t = 0;
        // ровный полёт 1 с
        for _ in 0..20 {
            t += 50;
            assert!(b.allow(ms(t), rate, 1.5));
        }
        // сервер стоял 400 мс: первая обработанная поза — старейшая из очереди, остальные отброшены как частые
        // (Ignore, < 25 мс), следующая принятая — на 8 тиков дальше
        t += 400;
        assert!(b.allow(ms(t), rate, 1.5));
        t += 30;
        assert!(b.allow(ms(t), rate, 1.5 * 8.0), "пачка после задержки должна пройти");
        for _ in 0..20 {
            t += 50;
            assert!(b.allow(ms(t), rate, 1.5));
        }
        // обман: вдвое быстрее разрешённого — запас кончается за несколько секунд
        let mut bad = 0;
        for _ in 0..200 {
            t += 50;
            if !b.allow(ms(t), rate, rate / 20.0 * 2.0) {
                bad += 1;
            }
        }
        assert!(bad > 50, "вдвое быстрее разрешённого — отказов {bad}");
    }

    /// Разворот во время задержки: пилот крутит корабль (крен + рыскание + тангаж ~7°/тик), сервер стоял 400 мс —
    /// первая поза после задержки принята, остальные отброшены как частые, следующая — на ~9 тиков поворота дальше.
    /// Должна пройти (раньше угол мерился от времени с прошлой принятой позы: 16.75° — откат и штраф).
    #[test]
    fn turn_budget_accepts_burst_after_stall() {
        let t0 = Instant::now();
        let ms = |m: u64| t0 + Duration::from_millis(m);
        let mut b = PoseBudget::new(t0);
        let mut t = 0;
        for _ in 0..200 {
            t += 50;
            assert!(b.allow_slack(ms(t), TURN_RATE, 7.0, TURN_SLACK), "ровный разворот 7°/тик");
        }
        t += 400;
        assert!(b.allow_slack(ms(t), TURN_RATE, 7.0, TURN_SLACK));
        t += 50;
        assert!(b.allow_slack(ms(t), TURN_RATE, 7.0 * 9.0, TURN_SLACK), "разворот после задержки должен пройти");
        for _ in 0..20 {
            t += 50;
            assert!(b.allow_slack(ms(t), TURN_RATE, 7.0, TURN_SLACK));
        }
        // мгновенные развороты на 90° каждый тик — не проходят
        let mut bad = 0;
        for _ in 0..100 {
            t += 50;
            if !b.allow_slack(ms(t), TURN_RATE, 90.0, TURN_SLACK) {
                bad += 1;
            }
        }
        assert!(bad > 60, "90°/тик — отказов {bad}");
    }

    /// Щит стоит только у корабля в мире внутри зоны: в ангаре и уничтоженный — прежнее место не считается.
    #[test]
    fn shield_zone_only_in_world() {
        assert!(in_zone(State::World, true));
        assert!(!in_zone(State::World, false));
        assert!(!in_zone(State::Hangar, true));
        assert!(!in_zone(State::Destroyed, true));
    }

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
    fn utility_drill_and_cargo() {
        let k = kind_index("corabll").unwrap();
        let mut s = Ship::new(1, k, SPACE, [0.0; 3], [0.0, 0.0, 0.0, 1.0], Some("a".into()), State::Hangar);
        assert_eq!(s.drill(), None); // стартовый набор — трюм
        let i = set_utility(k, &mut s.mods, "drill_1").unwrap();
        assert_eq!(hull_of(k).slots[i], Slot::Utility);
        assert_eq!(s.drill(), Some((32.0, 1.0)));
        assert_eq!(s.stats(), stats_for(k, &starter_mods(k))); // бур не меняет ход, щит, варп
        set_utility(k, &mut s.mods, "cargo_1").unwrap();
        assert_eq!(s.drill(), None);
        // бур не в своём слоте (подложен в оружие) — не работает
        s.mods[3] = Some("drill_1".into());
        assert_eq!(s.drill(), None);
        assert_eq!(drill_info_msg(Some((32.0, 1.0)))[..], ship_pkt(13).u8(1).f32(32.0).f32(50.0).take()[..]);
        assert_eq!(ship_perm(&["utility", "drill"]), None);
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

    fn mark(kind: u8, pos: [f64; 3], r: f64) -> Mark {
        Mark { id: "t".into(), name: "Т".into(), pos, r, rgb: 0, kind, info: String::new() }
    }

    fn dist(a: [f64; 3], b: [f64; 3]) -> f64 {
        dot(sub(a, b), sub(a, b)).sqrt()
    }

    #[test]
    fn warp_free_along_nose() {
        // без цели — 5000 по носу (нос +X)
        let from = [0.5, 70.0, 0.5];
        let (dir, len) = warp_path(from, [1.0, 0.0, 0.0], None, &[]).unwrap();
        assert_eq!(len, WARP_JUMP);
        let end = along(from, dir, len);
        assert!((end[0] - 5000.5).abs() < 1e-9 && (end[1] - 70.0).abs() < 1e-9 && (end[2] - 0.5).abs() < 1e-9);
        // нос после прыжка — по направлению прыжка
        let f = rot(look_q(dir), [0.0, 0.0, 1.0]);
        assert!((f[0] - 1.0).abs() < 1e-9);
    }

    #[test]
    fn warp_far_and_near_target() {
        let from = [0.0, 0.0, 0.0];
        // далёкая планета — 5000 в её сторону, нос не важен
        let far = mark(1, [30000.0, 0.0, 40000.0], 2000.0);
        let (dir, len) = warp_path(from, [0.0, 0.0, 1.0], Some(&far), &[]).unwrap();
        assert_eq!(len, WARP_JUMP);
        assert!((dir[0] - 0.6).abs() < 1e-9 && (dir[2] - 0.8).abs() < 1e-9);
        // близкая станция — встать на радиус + 80 от центра
        let near = mark(2, [0.0, 0.0, 3000.0], 20.0);
        let (dir, len) = warp_path(from, [1.0, 0.0, 0.0], Some(&near), &[]).unwrap();
        assert!((dist(along(from, dir, len), near.pos) - 100.0).abs() < 1e-6);
        // близкая планета (ближе 5000 + стоп) — радиус + 400; солнце — радиус + 1500
        let pl = mark(1, [6000.0, 0.0, 0.0], 2000.0);
        let (dir, len) = warp_path(from, [0.0, 0.0, 1.0], Some(&pl), &[]).unwrap();
        assert!((dist(along(from, dir, len), pl.pos) - 2400.0).abs() < 1e-6);
        let sun = mark(0, [0.0, 9000.0, 0.0], 6000.0);
        let (dir, len) = warp_path(from, [0.0, 0.0, 1.0], Some(&sun), &[]).unwrap();
        assert!((dist(along(from, dir, len), sun.pos) - 7500.0).abs() < 1e-6);
        // уже у цели — прыгать некуда
        assert!(warp_path([0.0, 0.0, 2350.0], [0.0, 0.0, 1.0], Some(&mark(1, [0.0, 0.0, 0.0], 2000.0)), &[]).is_err());
    }

    #[test]
    fn warp_stops_at_body_sphere() {
        // по носу через планету: центр (0,0,3000), радиус 1000 → конец у сферы 1400, т. е. z = 1600
        let from = [0.0, 0.0, 0.0];
        let body = ([0.0, 0.0, 3000.0], 1000.0);
        let (dir, len) = warp_path(from, [0.0, 0.0, 1.0], None, &[body]).unwrap();
        let end = along(from, dir, len);
        assert!((end[2] - 1600.0).abs() < 1e-6, "{end:?}");
        // мимо планеты — полные 5000
        let (_, len) = warp_path(from, [1.0, 0.0, 0.0], None, &[body]).unwrap();
        assert_eq!(len, WARP_JUMP);
        // старт внутри сферы (на орбите) — тело не мешает улететь
        let (_, len) = warp_path([0.0, 0.0, 1800.0], [0.0, 0.0, -1.0], None, &[body]).unwrap();
        assert_eq!(len, WARP_JUMP);
        // старт внутри оболочки носом в планету — сквозь неё нельзя (ревью 5 дек)
        assert!(warp_path([0.0, 0.0, 1800.0], [0.0, 0.0, 1.0], None, &[body]).is_err());
        // внутри сферы по касательной мимо самого тела — можно
        assert!(warp_path([0.0, 1300.0, 3000.0], [1.0, 0.0, 0.0], None, &[body]).is_ok());
        // край карты: от x = 198 000 по +X — только до 199 000
        let (_, len) = warp_path([198_000.0, 0.0, 0.0], [1.0, 0.0, 0.0], None, &[]).unwrap();
        assert!((len - 1000.0).abs() < 1e-6);
        assert!(warp_path([199_000.0, 0.0, 0.0], [1.0, 0.0, 0.0], None, &[]).is_err());
    }

    #[test]
    fn warp_stops_at_model_shell_s400() {
        let body = ([0.0, 0.0, 0.0], 1000.0);
        let s_of = |p: [f64; 3]| crate::space::shell_s(body.0, body.1, p);
        // по диагонали: модель достаёт до 1.44 r, остановка по шару r + 400 вошла бы внутрь (s < 0)
        let k = 5_000.0 / 3f64.sqrt();
        let from = [k, k, k];
        let nose = [-1.0, -1.0, -1.0];
        let (dir, len) = warp_path(from, nose, None, &[body]).unwrap();
        let end = along(from, dir, len);
        assert!((s_of(end) - 400.0).abs() < 0.1, "s = {}", s_of(end));
        let r_end = dot(end, end).sqrt();
        assert!(r_end > 1400.0 + 400.0, "остановка не по шару: {r_end}");
        // по оси — как раньше: центр на 1400
        let (dir, len) = warp_path([0.0, 0.0, 4000.0], [0.0, 0.0, -1.0], None, &[body]).unwrap();
        assert!((along([0.0, 0.0, 4000.0], dir, len)[2] - 1400.0).abs() < 0.1);
        // под углом: точка остановки всегда на s = 400 и не дальше пути
        for ang in [0.2f64, 0.5, 0.8, 1.1] {
            let from = [9000.0, 0.0, 0.0];
            let nose = [-ang.cos(), ang.sin() * 0.3, -ang.sin() * 0.2];
            let (dir, len) = warp_path(from, nose, None, &[body]).unwrap();
            let e = along(from, dir, len);
            assert!(s_of(e) >= 399.9, "угол {ang}: s = {}", s_of(e));
            if len < WARP_JUMP - 1.0 {
                assert!((s_of(e) - 400.0).abs() < 0.1, "угол {ang}: s = {}", s_of(e));
            }
        }
    }

    #[test]
    fn units() {
        assert_eq!(fmt_dist(420.4, SPACE), "420 км");
        assert_eq!(fmt_dist(39_712.0, SPACE), "39,7 св. лет");
        assert_eq!(fmt_dist(1000.0, SPACE), "1,0 св. лет");
        assert_eq!(fmt_dist(1234.0, crate::EARTH), "1234 б");
        assert_eq!((speed_unit(SPACE), speed_unit(crate::EARTH)), ("км/с", "б/с"));
    }

    #[test]
    fn box_against_blocks() {
        let dir = std::env::temp_dir().join(format!("mc189-warp-box-{}", std::process::id()));
        let mut w = World::new(dir.clone(), crate::world::WorldKind::Space);
        let k = kind_index("corabll").unwrap();
        let q = [0.0, 0.0, 0.0, 1.0];
        let p = [100.5, 500.5, 100.5];
        let free = !box_hits_blocks(&w, k, p, q);
        w.set(100, 500, 105, crate::world::STONE); // внутри коробки (полудлина 6.6 по Z)
        assert!(box_hits_blocks(&w, k, p, q));
        w.set(100, 500, 105, AIR);
        w.set(100, 500, 120, crate::world::STONE); // далеко за носом
        assert_eq!(!box_hits_blocks(&w, k, p, q), free);
        let _ = std::fs::remove_dir_all(&dir);
    }

    /// Вход: над местом входа (Y_IN) постройка — корабль ставится выше, на свободное место ниже Y_OUT; свободно — как было.
    #[test]
    fn entry_rises_above_buildings() {
        let dir = std::env::temp_dir().join(format!("mc189-entry-box-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let mut w = World::new(dir.clone(), crate::world::WorldKind::Planet(0));
        let k = kind_index("corabll").unwrap();
        let pw = planet_world::get(0);
        let (y_in, y_out) = (pw.y_in() as f64, pw.y_out() as f64);
        let (p, nose) = pt::entry_pose(0, [1e9, 0.0, 0.0], [-1.0, 0.0, 0.0]);
        let q = look_q(nose);
        assert_eq!(p[1], y_in);
        assert_eq!(free_entry(&w, k, p, q, y_out), p);
        // башня 3×3 от Y_IN − 10 до Y_IN + 40 под местом входа (и её образ через период)
        let (bx, bz) = (p[0].floor() as i32, p[2].floor() as i32);
        for y in (y_in as i32 - 10)..=(y_in as i32 + 40) {
            for dx in -1..=1 {
                for dz in -1..=1 {
                    w.set(bx + dx, y, bz + dz, crate::world::STONE);
                }
            }
        }
        assert!(box_hits_blocks(&w, k, p, q));
        let e = free_entry(&w, k, p, q, y_out);
        assert_eq!((e[0], e[2]), (p[0], p[2]));
        assert!(e[1] > y_in + 40.0 && e[1] < y_out - 31.0 && !box_hits_blocks(&w, k, e, q), "{e:?}");
        // образ x + W — то же самое
        let pi = [p[0] + pw.w as f64, p[1], p[2]];
        assert!(box_hits_blocks(&w, k, pi, q));
        // вся высота до выхода застроена — выше выхода, но не в блоках
        for y in (y_in as i32 + 40)..=(y_out as i32 + 20) {
            for dx in -1..=1 {
                for dz in -1..=1 {
                    w.set(bx + dx, y, bz + dz, crate::world::STONE);
                }
            }
        }
        let e = free_entry(&w, k, p, q, y_out);
        assert!(e[1] > y_out && !box_hits_blocks(&w, k, e, q), "{e:?}");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn marks_and_perms() {
        let st = Ships { list: Vec::new(), next: 1, dirs: Vec::new(), pending_tp: HashMap::new(), nav: HashMap::new(), last_save: Instant::now(), dirty: false };
        assert!(marks_for(&st, "x", crate::EARTH).is_empty());
        let m = marks_for(&st, "x", SPACE);
        assert_eq!(m[0].id, "sun");
        assert_eq!(m.iter().filter(|m| m.kind == 1).count(), 9);
        assert_eq!(find_mark(&m, "planet0").unwrap().name, "Гея");
        assert_eq!(find_mark(&m, "сахра").unwrap().id, "planet2");
        assert_eq!(find_mark(&m, "1").unwrap().id, "sun");
        assert!(m[0].info.starts_with("Звезда системы"));
        let msg = marks_msg(&m);
        assert_eq!(msg[msg.iter().position(|&b| b == 11).unwrap() + 1..][..2], (m.len() as u16).to_be_bytes());
        // запись заканчивается описанием: последняя запись (hub) — строка описания в самом конце пакета
        assert!(msg.ends_with("Станция-хаб: торговля, верфь, обучение.".as_bytes()));
        assert_eq!(ship_perm(&["call"]), None);
        assert_eq!(ship_perm(&[]), None);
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

    /// Смена мира оборвалась между записями двух ships.json: корабль в обоих файлах — загрузка берёт запись с большим
    /// `wgen` (новый мир), а не теряет и не удваивает корабль. Порядок записи: сначала новый мир.
    #[test]
    fn load_dedupes_ship_moved_between_worlds() {
        let root = std::env::temp_dir().join(format!("mc189-ships-dup-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let dirs: Vec<PathBuf> = (0..3).map(|i| root.join(format!("w{i}"))).collect();
        for d in &dirs {
            std::fs::create_dir_all(d).unwrap();
        }
        let k = kind_index("corabll").unwrap();
        let q = [0.0, 0.0, 0.0, 1.0];
        let mut st = Ships { list: Vec::new(), next: 9, dirs: dirs.clone(), pending_tp: HashMap::new(), nav: HashMap::new(), last_save: Instant::now(), dirty: false };
        st.list.push(Ship::new(7, k, 1, [1.0, 70.0, 2.0], q, Some("bob".into()), State::World));
        st.save_all();
        // переезд 1 → 2, «процесс умер» после записи нового мира (старый файл не переписан)
        st.list[0].wgen += 1;
        st.list[0].wid = 2;
        st.list[0].pos = [5.0, 400.0, 6.0];
        st.save_world(2);
        let a = std::fs::read_to_string(dirs[1].join("ships.json")).unwrap();
        let b = std::fs::read_to_string(dirs[2].join("ships.json")).unwrap();
        assert!(a.contains("\"id\": 7") && b.contains("\"id\": 7"));
        let ld = Ships::load(dirs.clone());
        assert_eq!(ld.list.len(), 1);
        assert_eq!((ld.list[0].wid, ld.list[0].pos[1], ld.list[0].wgen), (2, 400.0, 1));
        // и в обратном порядке файлов (большой счётчик в первом прочитанном)
        let ld2 = Ships::load(vec![dirs[0].clone(), dirs[2].clone(), dirs[1].clone()]);
        assert_eq!((ld2.list.len(), ld2.list[0].wid), (1, 1));
        assert_eq!(ld2.list[0].pos[1], 400.0);
        // save_moved пишет оба; после него — одна запись
        ld.save_moved(1, 2);
        assert!(!std::fs::read_to_string(dirs[1].join("ships.json")).unwrap().contains("\"id\": 7"));
        let _ = std::fs::remove_dir_all(&root);
    }

    /// Окно «Ангар»: строки, подробности, кнопки доступны/недоступны по состоянию (docs/UI-V1.md §3, §5).
    #[test]
    fn hangar_json() {
        let mut st = Ships { list: Vec::new(), next: 1, dirs: Vec::new(), pending_tp: HashMap::new(), nav: HashMap::new(), last_save: Instant::now(), dirty: false };
        let k = kind_index("corabll").unwrap();
        let bob = Some("bob".to_string());
        let q = [0.0, 0.0, 0.0, 1.0];
        st.list.push(Ship::new(1, k, SPACE, [0.0; 3], q, bob.clone(), State::Hangar));
        let mut w = Ship::new(2, k, SPACE, [300.0, 0.0, 400.0], q, bob.clone(), State::World);
        w.hull = 350.0;
        st.list.push(w);
        let mut d = Ship::new(3, k, SPACE, [0.0; 3], q, bob.clone(), State::Destroyed);
        d.destroyed_at = unix_now();
        d.hull = 0.0;
        st.list.push(d);
        st.list.push(Ship::new(4, k, SPACE, [0.0; 3], q, Some("other".into()), State::World));
        let mut f = Ship::new(5, k, SPACE, [0.0; 3], q, bob.clone(), State::World);
        f.pilot = Some(77);
        st.list.push(f);
        let pilots: HashMap<i32, String> = [(77, "Pilot".to_string()), (10, "Bob".to_string())].into_iter().collect();
        let me = Viewer { name: "Bob".into(), eid: 10, wid: SPACE, pos: [0.0; 3] };
        let btn = |v: &Value, id: &str| v["buttons"].as_array().unwrap().iter().find(|b| b["id"] == id).map(|b| b["enabled"].as_bool().unwrap());

        let v = hangar_window(&st, &me, "", &pilots);
        assert_eq!((v["id"].as_str(), v["type"].as_str(), v["title"].as_str()), (Some("hangar"), Some("list"), Some("АНГАР")));
        let items = v["items"].as_array().unwrap();
        assert_eq!(items.len(), 4, "чужой корабль 4 не в списке");
        assert_eq!(v["subtitle"], "Кораблей: 4");
        let sub = |key: &str| items.iter().find(|i| i["key"] == key).unwrap()["sub"].as_str().unwrap().to_string();
        assert_eq!(sub("ship1"), "В ангаре");
        assert_eq!(sub("ship2"), "В мире · 500 км");
        assert!(sub("ship3").starts_with("Уничтожен · ещё "), "{}", sub("ship3"));
        assert_eq!(sub("ship5"), "Летит: Pilot");
        assert_eq!(items[1]["right"], "88%");
        assert_eq!(items[2]["dim"], true);
        assert_eq!(items[0]["icon"], "ship");
        assert!(serde_json::to_string(&v).unwrap().len() <= 30000);
        // ничего не выбрано — первый; подробности
        assert_eq!(v["selected"], "ship1");
        let det = &v["detail"];
        assert_eq!(det["title"].as_str(), Some(kinds()[k].title.as_str()));
        assert_eq!(det["subtitle"], "корвет · боевой");
        assert_eq!(det["rows"][0], json!(["Состояние", "В ангаре"]));
        assert_eq!(det["rows"][1], json!(["Скорость", "30 км/с · форсаж 50"]));
        assert_eq!(det["bars"][0]["max"], 400.0);
        assert_eq!(det["bars"][1]["value"], 100.0);
        assert_eq!(det["slots"][0], json!({"label": "Двигатель", "value": "Двигатель I", "dim": false}));
        assert_eq!(det["slots"][4]["dim"], true);
        assert_eq!((btn(&v, "call"), btn(&v, "store"), btn(&v, "route"), btn(&v, "close")), (Some(true), Some(false), Some(false), Some(true)));
        // в мире: убрать и маршрут доступны, место — в строках
        let v = hangar_window(&st, &me, "ship2", &pilots);
        assert_eq!(v["selected"], "ship2");
        assert_eq!(v["detail"]["rows"][1], json!(["Место", "Космос · 300 0 400"]));
        assert_eq!((btn(&v, "call"), btn(&v, "store"), btn(&v, "route")), (Some(true), Some(true), Some(true)));
        // на Земле маршрута к кораблю в космосе нет (метки кораблей — только в космосе)
        let earth = Viewer { name: "bob".into(), eid: 10, wid: crate::EARTH, pos: [0.0; 3] };
        let v = hangar_window(&st, &earth, "ship2", &pilots);
        assert_eq!((btn(&v, "store"), btn(&v, "route")), (Some(true), Some(false)));
        assert_eq!(v["items"][1]["sub"], "В мире · Космос");
        // уничтожен недавно — вызвать нельзя; летит другой — ни вызвать, ни убрать
        let v = hangar_window(&st, &me, "ship3", &pilots);
        assert_eq!((btn(&v, "call"), btn(&v, "store")), (Some(false), Some(false)));
        let v = hangar_window(&st, &me, "ship5", &pilots);
        assert_eq!((btn(&v, "call"), btn(&v, "store"), btn(&v, "route")), (Some(false), Some(false), Some(true)));
        // уничтожен давно — можно вызвать
        st.get_mut(3).unwrap().destroyed_at = unix_now() - RESPAWN_SECS;
        assert_eq!(btn(&hangar_window(&st, &me, "ship3", &pilots), "call"), Some(true));
        // сам пилот — вызывать нельзя
        st.get_mut(5).unwrap().pilot = Some(10);
        assert_eq!(btn(&hangar_window(&st, &me, "ship1", &pilots), "call"), Some(false));
        // неизвестный выбор — первый; нет кораблей — пусто, только «Закрыть»
        assert_eq!(hangar_window(&st, &me, "ship4", &pilots)["selected"], "ship1");
        let nobody = Viewer { name: "nobody".into(), eid: 11, wid: SPACE, pos: [0.0; 3] };
        let v = hangar_window(&st, &nobody, "", &pilots);
        assert_eq!(v["items"].as_array().unwrap().len(), 0);
        assert_eq!(v["selected"], "");
        assert!(v["detail"].is_null());
        assert_eq!(v["buttons"].as_array().unwrap().len(), 1);
        assert!(v["empty"].as_str().unwrap().starts_with("Кораблей нет"));
    }
}
