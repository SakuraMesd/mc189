//! Башни ИИ: состояние, заражённые зоны, снос и награда (docs/TOWERS-DRILL-5G.md §2.3–§9).
//! Постройки и места — space_towers.rs (генератор). Здесь: towers.json (места мира, состояние), сверка при первом
//! старте, зона (тикер раз в секунду: доза излучения, надписи, частицы, MC189|Zone), узлы и ядро, зачистка
//! («смерть» башни, сундук-тайник, опыт), повторное заражение, команды /tower, крючок этапа 6 (`zones`, `zone_at`,
//! `spawn_points`, `TowerEvent`).
//!
//! Замки: под замком башен (`Shared.towers`) не берутся никакие другие замки и нет ввода-вывода. Порядок `ships → towers`
//! допустим (метки и щиты под замком кораблей), обратного нет.
use crate::chest;
use crate::planet_world::{self, PLANET_BASE};
use crate::proto::{chat_json, Buf};
use crate::space_towers::{self as gen, TPlan, TowerSite};
use crate::world::{block, BlockState, AIR};
use crate::{send, Out, Shared};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::sync::mpsc::UnboundedSender;

/// Повторное заражение через 3 суток после зачистки.
pub const REINFECT_SECS: u64 = 3 * 24 * 3600;
/// Если ядро некуда поставить — следующая попытка через сутки.
const RETRY_SECS: u64 = 24 * 3600;
/// Тайник открывают только участники столько секунд.
const LOCK_SECS: u64 = 300;
/// Сброс прочности ядра без ударов.
const HP_RESET: Duration = Duration::from_secs(600);
/// Защита от излучения после входа в мир планеты.
const ENTRY_GRACE: Duration = Duration::from_secs(10);
/// Защита входа даётся нику в мире раз в столько (перезаход каждые 9 с не прячет от излучения).
const GRACE_ONCE: Duration = Duration::from_secs(60);
const FILE_VERSION: u64 = 2;
const CHANNEL: &str = "MC189|Zone";

fn now_secs() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs())
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum St {
    Alive,
    /// ядро меняется на сундук (защита ядра держится)
    Clearing,
    Cleared,
}

pub struct TState {
    pub site: TowerSite,
    pub plan: Arc<TPlan>,
    pub state: St,
    pub infection: u32,
    /// живые узлы: бит i — узел i
    pub nodes: u32,
    pub hp: f64,
    pub last_hit: Option<Instant>,
    /// снятая прочность по нику (строчными)
    pub dmg: HashMap<String, f64>,
    /// копилка опыта шахтёрства (выплата только при зачистке)
    pub bank: HashMap<String, u64>,
    pub node_by: HashSet<String>,
    /// сколько четвертей прочности уже «отдали»
    pub kicks: u8,
    pub at: u64,
    pub by: Vec<String>,
    pub admin: bool,
    pub lock_until: Option<Instant>,
    /// повторное заражение ждёт: причина
    pub wait: Option<String>,
    pub next_try: u64,
}

impl TState {
    fn new(site: TowerSite, plan: Arc<TPlan>) -> Self {
        let n = plan.nodes.len();
        let hp = site.info().hp;
        TState {
            site,
            plan,
            state: St::Alive,
            infection: 0,
            nodes: (1u32 << n) - 1,
            hp,
            last_hit: None,
            dmg: HashMap::new(),
            bank: HashMap::new(),
            node_by: HashSet::new(),
            kicks: 0,
            at: 0,
            by: Vec::new(),
            admin: false,
            lock_until: None,
            wait: None,
            next_try: 0,
        }
    }
    pub fn alive(&self) -> bool {
        self.state != St::Cleared
    }
    pub fn nodes_left(&self) -> u32 {
        self.nodes.count_ones()
    }
    fn full_hp(&mut self) {
        self.hp = self.site.info().hp;
        self.dmg.clear();
        self.bank.clear();
        self.node_by.clear();
        self.kicks = 0;
        self.last_hit = None;
    }
    fn participants(&self) -> Vec<String> {
        let need = self.site.info().hp * 0.05;
        let mut v: Vec<String> = self.dmg.iter().filter(|(_, d)| **d >= need - 1e-9).map(|(n, _)| n.clone()).collect();
        for n in &self.node_by {
            if !v.contains(n) {
                v.push(n.clone());
            }
        }
        v.sort();
        v
    }
    fn stage(&self) -> i8 {
        let max = self.site.info().hp;
        if self.hp >= max {
            -1
        } else {
            ((10.0 * (1.0 - self.hp / max)).floor() as i8).clamp(0, 9)
        }
    }
}

pub struct WT {
    pub rank: usize,
    dir: PathBuf,
    pub sites: Vec<TState>,
    pub rejected: Vec<(String, String)>,
    dirty: bool,
}

#[derive(Default)]
pub struct Towers {
    pub worlds: Vec<WT>,
}

impl Towers {
    fn world(&self, wid: usize) -> Option<&WT> {
        let r = planet_world::planet_of(wid)?;
        self.worlds.iter().find(|w| w.rank == r)
    }
    fn world_mut(&mut self, wid: usize) -> Option<&mut WT> {
        let r = planet_world::planet_of(wid)?;
        self.worlds.iter_mut().find(|w| w.rank == r)
    }
}

// ---------- крючок этапа 6 ----------

#[allow(dead_code)] // крючок этапа 6
#[derive(Clone, Debug)]
pub struct Zone {
    pub id: String,
    pub wid: usize,
    pub class: u8,
    pub x: f64,
    pub z: f64,
    pub ground: i32,
    pub radius: f64,
    pub alive: bool,
    pub infection: u32,
}

#[allow(dead_code)] // крючок этапа 6
#[derive(Clone, Debug)]
pub enum TowerEvent {
    CoreHit { id: String, by: String, hp: f64 },
    NodeBroken { id: String, by: String },
    Cleared { id: String, by: Vec<String> },
    Reset { id: String },
}

type Sub = fn(&Shared, &TowerEvent);

fn subs() -> &'static Mutex<Vec<Sub>> {
    static S: std::sync::OnceLock<Mutex<Vec<Sub>>> = std::sync::OnceLock::new();
    S.get_or_init(|| Mutex::new(Vec::new()))
}

/// Подписаться на события башен (этап 6: дроны, этап 7: кредиты). Вызов — вне замка башен.
#[allow(dead_code)]
pub fn on_event(f: Sub) {
    subs().lock().unwrap().push(f);
}

fn emit(sh: &Shared, ev: TowerEvent) {
    let list: Vec<Sub> = subs().lock().unwrap().clone();
    for f in list {
        f(sh, &ev);
    }
}

fn zone_of(s: &TState) -> Zone {
    Zone {
        id: s.site.id.clone(),
        wid: s.site.wid(),
        class: s.site.class,
        x: s.site.x as f64 + 0.5,
        z: s.site.z as f64 + 0.5,
        ground: s.site.ground,
        radius: s.site.info().r,
        alive: s.alive(),
        infection: s.infection,
    }
}

/// Все зоны мира (живые и зачищенные).
#[allow(dead_code)] // крючок этапа 6
pub fn zones(sh: &Shared, wid: usize) -> Vec<Zone> {
    let t = sh.towers.lock().unwrap();
    t.world(wid).map_or(Vec::new(), |w| w.sites.iter().map(zone_of).collect())
}

/// Сила k зоны в точке (край 0, центр 1): цилиндр радиуса R, высота ground − 64 … ground + 192.
pub fn k_at(site: &TowerSite, x: f64, y: f64, z: f64) -> Option<f64> {
    if !(x.is_finite() && y.is_finite() && z.is_finite()) {
        return None;
    }
    let p = planet_world::get(site.rank);
    let d = gen::wdist(p, x, z, site.x as f64 + 0.5, site.z as f64 + 0.5);
    let r = site.info().r;
    if d >= r || y < (site.ground - 64) as f64 || y > (site.ground + 192) as f64 {
        return None;
    }
    Some((1.0 - d / r).clamp(0.0, 1.0))
}

/// Живая зона в точке: (номер места, k) с наибольшим k.
fn best_zone(w: &WT, x: f64, y: f64, z: f64) -> Option<(usize, f64)> {
    w.sites.iter().enumerate().filter(|(_, s)| s.alive()).filter_map(|(i, s)| k_at(&s.site, x, y, z).map(|k| (i, k))).max_by(|a, b| a.1.total_cmp(&b.1))
}

/// Живая зона в точке мира wid и её сила.
#[allow(dead_code)]
pub fn zone_at(sh: &Shared, wid: usize, x: f64, y: f64, z: f64) -> Option<(Zone, f64)> {
    let t = sh.towers.lock().unwrap();
    let w = t.world(wid)?;
    best_zone(w, x, y, z).map(|(i, k)| (zone_of(&w.sites[i]), k))
}

/// Сила зоны под замком башен (щиты кораблей: ships → towers).
pub fn k_locked(t: &Towers, wid: usize, x: f64, y: f64, z: f64) -> Option<f64> {
    let w = t.world(wid)?;
    best_zone(w, x, y, z).map(|e| e.1)
}

/// Площадки дронов башни, кроме попавших в изменённые кубы.
#[allow(dead_code)]
pub fn spawn_points(sh: &Shared, id: &str) -> Vec<(i32, i32, i32)> {
    let pads: Option<(usize, Vec<(i32, i32, i32)>)> = {
        let t = sh.towers.lock().unwrap();
        t.worlds.iter().flat_map(|w| w.sites.iter()).find(|s| s.site.id == id).map(|s| (s.site.wid(), s.plan.pads.clone()))
    };
    let Some((wid, pads)) = pads else { return Vec::new() };
    let w = sh.worlds[wid].lock().unwrap();
    pads.into_iter().filter(|p| !w.is_modified(p.0 >> 4, (p.1 - 1) >> 4, p.2 >> 4) && !w.is_modified(p.0 >> 4, p.1 >> 4, p.2 >> 4)).collect()
}

/// Кольцо по силе: 1 внешнее (предупреждение), 2 среднее, 3 внутреннее.
pub fn ring(k: f64) -> u8 {
    if k >= 0.7 {
        3
    } else if k >= 0.3 {
        2
    } else {
        1
    }
}

// ---------- атомики игрока (без замка players) ----------

/// Зона игрока: тикер пишет, соединение читает (восстановление, доза).
#[derive(Default)]
pub struct ZoneCell {
    /// 0 — вне зоны; иначе 1<<63 | класс<<32 | k×1000<<16 | номер места
    pub zone: AtomicU64,
    /// счётчик «положенных» доз излучения
    pub rad: AtomicU32,
    pub in_ship: AtomicBool,
}

pub fn pack(idx: usize, class: u8, k: f64) -> u64 {
    1u64 << 63 | (class as u64) << 32 | (((k.clamp(0.0, 1.0) * 1000.0) as u64) << 16) | (idx as u64 & 0xFFFF)
}

pub fn unpack_k(z: u64) -> f64 {
    if z == 0 {
        0.0
    } else {
        ((z >> 16) & 0xFFFF) as f64 / 1000.0
    }
}

/// Сила зоны для игрока в мире wid: вне миров планет — всегда 0, даже если атомик ещё не обнулён тикером
/// (смерть в зоне → хаб, /space, /hangar, корабль: восстановление здоровья там не блокируется).
pub fn zone_k(wid: usize, z: u64) -> f64 {
    if planet_world::planet_of(wid).is_none() {
        0.0
    } else {
        unpack_k(z)
    }
}

// ---------- запись на время своих правок ----------

thread_local! {
    static WRITING: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
}

/// Правка мира путём башен (ядро → сундук, повторное заражение): защита ядра её пропускает.
fn with_write<T>(f: impl FnOnce() -> T) -> T {
    WRITING.with(|w| w.set(true));
    let r = f();
    WRITING.with(|w| w.set(false));
    r
}

/// Клетку нельзя менять обычным путём (apply_block, apply_bulk): ядро живой башни (или зачищаемой).
pub fn guarded(sh: &Shared, wid: usize, x: i32, y: i32, z: i32) -> bool {
    if WRITING.with(|w| w.get()) || planet_world::planet_of(wid).is_none() {
        return false;
    }
    let Some(i) = gen::core_at(wid, x, y, z) else { return false };
    let t = sh.towers.lock().unwrap();
    t.world(wid).and_then(|w| w.sites.get(i)).is_some_and(|s| s.alive())
}

// ---------- towers.json ----------

fn read_json(path: &std::path::Path) -> Option<Value> {
    let v: Value = serde_json::from_slice(&std::fs::read(path).ok()?).ok()?;
    (v["version"].as_u64().unwrap_or(0) <= FILE_VERSION && v["sites"].is_array()).then_some(v)
}

/// Ok(None) — файла нет; Err — испорчен и он, и копия.
fn load_file(dir: &std::path::Path) -> Result<Option<Value>, String> {
    let path = dir.join("towers.json");
    let bak = dir.join("towers.json.bak");
    if !path.exists() && !bak.exists() {
        return Ok(None);
    }
    if let Some(v) = read_json(&path) {
        return Ok(Some(v));
    }
    if let Some(v) = read_json(&bak) {
        println!("ВНИМАНИЕ: {} не прочитан — взята копия towers.json.bak", path.display());
        return Ok(Some(v));
    }
    Err(format!("towers.json мира {} повреждён: восстановите towers.json.bak или удалите файл осознанно", dir.display()))
}

fn write_safe(path: &std::path::Path, b: &[u8]) -> std::io::Result<()> {
    use std::io::Write;
    let tmp = path.with_extension("tmp");
    {
        let mut f = std::fs::File::create(&tmp)?;
        f.write_all(b)?;
        f.sync_all()?;
    }
    if path.exists() {
        let _ = std::fs::copy(path, path.with_extension("json.bak"));
    }
    std::fs::rename(&tmp, path)
}

fn to_json(w: &WT) -> Value {
    let sites: Vec<Value> = w
        .sites
        .iter()
        .map(|s| {
            let mut e = json!({"id": s.site.id, "class": s.site.class, "state": if s.alive() { "alive" } else { "cleared" }, "infection": s.infection});
            if !s.alive() {
                e["at"] = json!(s.at);
                // замок тайника — абсолютным временем: перезапуск в первые 5 минут его не снимает
                if let Some(left) = s.lock_until.and_then(|t| t.checked_duration_since(Instant::now())).filter(|d| !d.is_zero()) {
                    e["lock_until"] = json!(now_secs() + left.as_secs() + 1);
                }
                e["by"] = json!(s.by);
                e["admin"] = json!(s.admin);
                if s.next_try > 0 {
                    e["next_try"] = json!(s.next_try);
                }
            }
            e
        })
        .collect();
    let rej: Vec<Value> = w.rejected.iter().map(|(id, why)| json!({"id": id, "why": why})).collect();
    json!({"version": FILE_VERSION, "layout": gen::LAYOUT_VERSION, "sites": sites, "rejected": rej})
}

/// Файлы к записи (изменённые миры) — снимок под замком, запись вне его.
fn snapshot(t: &mut Towers, force: bool) -> Vec<(PathBuf, Vec<u8>)> {
    let mut out = Vec::new();
    for w in t.worlds.iter_mut().filter(|w| w.dirty || force) {
        w.dirty = false;
        if let Ok(b) = serde_json::to_vec_pretty(&to_json(w)) {
            out.push((w.dir.join("towers.json"), b));
        }
    }
    out
}

/// Сохранить towers.json (автосохранение и остановка — раньше миров).
pub fn save(sh: &Shared, force: bool) {
    let snap = snapshot(&mut sh.towers.lock().unwrap(), force);
    for (path, b) in snap {
        if let Err(e) = write_safe(&path, &b) {
            println!("ВНИМАНИЕ: {} не сохранён: {e}", path.display());
        }
    }
}

// ---------- старт: места, сверка, перенос, починка ----------

/// Что мешает башне в цилиндре R + 16 (кубы, поставленные блоки, хранилища).
fn conflict(s: &TowerSite, modified: &[(i32, i32, i32)], placed: &[(i32, i32, i32)], stores: &[(i32, i32, i32, &'static str)]) -> Option<String> {
    let p = planet_world::get(s.rank);
    let r = s.info().r + 16.0;
    let (cx, cz) = (s.x as f64 + 0.5, s.z as f64 + 0.5);
    let (ylo, yhi) = (s.ground - 64, s.ground + 192);
    for &(kx, ky, kz) in modified {
        if ky * 16 + 15 < ylo || ky * 16 > yhi {
            continue;
        }
        if gen::wdist(p, cx, cz, (kx * 16 + 8) as f64, (kz * 16 + 8) as f64) - 11.32 <= r {
            return Some(format!("изменённый куб {kx},{ky},{kz}"));
        }
    }
    for &(x, y, z) in placed {
        if (ylo..=yhi).contains(&y) && gen::wdist(p, cx, cz, x as f64 + 0.5, z as f64 + 0.5) <= r {
            return Some(format!("поставленный блок {x} {y} {z}"));
        }
    }
    for &(x, y, z, what) in stores {
        if (ylo..=yhi).contains(&y) && gen::wdist(p, cx, cz, x as f64 + 0.5, z as f64 + 0.5) <= r {
            return Some(format!("{what} {x} {y} {z}"));
        }
    }
    None
}

/// Замок тайника из towers.json (абсолютное время, с) → Instant; истёк или нет — None.
fn lock_from(e: &Value, now: u64) -> Option<Instant> {
    let until = e["lock_until"].as_u64()?;
    (until > now).then(|| Instant::now() + Duration::from_secs((until - now).min(LOCK_SECS + 60)))
}

/// Зачищенная башня, у которой в мире осталось ядро (сбой между зачисткой и автосохранением мира: towers.json и
/// chests.json уже записаны, мир — нет): правки, как после зачистки — ядро → сундук (лут — прежняя отложенная запись
/// chests.json), узлы → воздух, жилы и полосы гаснут, стекло — обычное. Ядра нет — ничего.
fn cleared_leftovers(plan: &TPlan, get: &dyn Fn(i32, i32, i32) -> BlockState) -> Vec<(i32, i32, i32, BlockState)> {
    let c = plan.core;
    if get(c.0, c.1, c.2) != gen::CORE {
        return Vec::new();
    }
    let mut ch = vec![(c.0, c.1, c.2, block(chest::BLOCK, 2))];
    for n in &plan.nodes {
        if get(n.0, n.1, n.2) == gen::NODE {
            ch.push((n.0, n.1, n.2, AIR));
        }
    }
    for c in plan.stripes.iter().chain(plan.conduits.iter().flatten()) {
        if get(c.0, c.1, c.2) == gen::CONDUIT {
            ch.push((c.0, c.1, c.2, gen::PLATE));
        }
    }
    for c in &plan.glass {
        if get(c.0, c.1, c.2) == gen::RED_GLASS {
            ch.push((c.0, c.1, c.2, gen::GLASS));
        }
    }
    ch
}

/// Точка попадает в постройку или во внутреннее кольцо (перенос при появлении новой башни).
fn inside_danger(s: &TowerSite, x: f64, y: f64, z: f64) -> bool {
    k_at(s, x, y, z).is_some_and(|k| k >= 0.7)
}

/// Старт сервера (до открытия порта): места каждого мира планеты из towers.json, новые — сверкой с миром,
/// генератор получает итоговые места; новые башни выносят игроков и корабли; починка рассинхрона файлов.
pub fn init(sh: &Shared, dirs: &[PathBuf]) -> Result<(), String> {
    let mut worlds = Vec::new();
    for rank in 0..planet_world::PLANET_COUNT {
        let wid = PLANET_BASE + rank;
        let dir = dirs[wid].clone();
        let file = load_file(&dir)?;
        let mut sites: Vec<TowerSite> = Vec::new();
        let mut meta: HashMap<String, Value> = HashMap::new();
        let mut rejected: Vec<(String, String)> = Vec::new();
        let had = file.is_some();
        if let Some(v) = &file {
            for e in v["sites"].as_array().into_iter().flatten() {
                let Some(id) = e["id"].as_str() else { continue };
                let Some((r, gx, gz)) = gen::parse_id(id).filter(|e| e.0 == rank) else {
                    println!("ВНИМАНИЕ: towers.json мира {wid}: чужое место «{id}» пропущено");
                    continue;
                };
                let cls = e["class"].as_u64().map_or(gen::base_class(r), |c| c.clamp(1, 4) as u8);
                if sites.iter().any(|s| s.id == id) {
                    continue;
                }
                sites.push(gen::site_at(r, gx, gz, cls));
                meta.insert(id.to_string(), e.clone());
            }
            for e in v["rejected"].as_array().into_iter().flatten() {
                if let (Some(id), Some(why)) = (e["id"].as_str(), e["why"].as_str()) {
                    rejected.push((id.to_string(), why.to_string()));
                }
            }
        }
        // новые места: сверка с изменённым миром (кубы, placed, сундуки, печи)
        let mut added = Vec::new();
        if sites.len() < gen::COUNTS[rank] {
            let modified = sh.worlds[wid].lock().unwrap().modified_keys();
            let placed = sh.placed.lock().unwrap().positions(wid);
            let mut stores: Vec<(i32, i32, i32, &'static str)> = sh.chests.lock().unwrap().map.keys().filter(|k| k.0 == wid).map(|k| (k.1, k.2, k.3, "сундук")).collect();
            stores.extend(sh.furn.lock().unwrap().map.keys().filter(|k| k.0 == wid).map(|k| (k.1, k.2, k.3, "печь")));
            let rej_ids: HashSet<String> = rejected.iter().map(|e| e.0.clone()).collect();
            let (new, rej) = gen::select(rank, &sites, &|id| rej_ids.contains(id), &mut |s| conflict(s, &modified, &placed, &stores));
            for (id, why) in &rej {
                println!("башни: {} — место {id} отклонено ({why})", planet_world::get(rank).name);
            }
            rejected.extend(rej);
            added = new;
        }
        let changed = !added.is_empty() || !had;
        sites.extend(added.iter().cloned());
        let act = gen::set_active(rank, sites.clone());
        let mut w = WT { rank, dir, sites: Vec::new(), rejected, dirty: changed };
        for a in act.iter() {
            let mut st = TState::new(a.site.clone(), a.plan.clone());
            if let Some(e) = meta.get(&a.site.id) {
                st.infection = e["infection"].as_u64().unwrap_or(0) as u32;
                if e["state"].as_str() == Some("cleared") {
                    st.state = St::Cleared;
                    st.at = e["at"].as_u64().unwrap_or(0);
                    st.by = e["by"].as_array().into_iter().flatten().filter_map(|n| n.as_str().map(String::from)).collect();
                    st.admin = e["admin"].as_bool().unwrap_or(false);
                    st.next_try = e["next_try"].as_u64().unwrap_or(0);
                    st.lock_until = lock_from(e, now_secs());
                }
            }
            w.sites.push(st);
        }
        // перенос игроков и кораблей из постройки/внутреннего кольца новых башен — на место посадки
        if !added.is_empty() {
            let land = planet_world::get(rank).landing();
            let hit = |x: f64, y: f64, z: f64| added.iter().any(|s| inside_danger(s, x, y, z));
            let mut moved = 0;
            for name in crate::accounts::profile_names() {
                if let Some(mut p) = crate::accounts::load_profile(&name).filter(|p| p.wid == wid) {
                    if hit(p.x, p.y, p.z) {
                        (p.x, p.y, p.z) = land;
                        crate::accounts::save_profile(&name, &p);
                        moved += 1;
                    }
                }
            }
            let ships = sh.ships.lock().unwrap().relocate(wid, &hit, [land.0, land.1 + 2.0, land.2]);
            if moved > 0 || ships > 0 {
                println!("башни: {} — перенесено на место посадки: игроков {moved}, кораблей {ships}", planet_world::get(rank).name);
            }
        }
        // починка: у живой башни на месте ядра не 1037 → зачищена (без нового лута), узлы — по миру;
        // у зачищенной ядро осталось (мир не успел сохраниться) → сундук на его место, как после зачистки
        {
            let mut wd = sh.worlds[wid].lock().unwrap();
            for s in w.sites.iter_mut() {
                let c = s.plan.core;
                if s.state == St::Cleared {
                    let ch = cleared_leftovers(&s.plan, &|x, y, z| wd.get(x, y, z));
                    if !ch.is_empty() {
                        println!("башни: {} — у зачищенной башни {} в мире осталось ядро — на его место тайник", planet_world::get(rank).name, s.site.id);
                        for (x, y, z, b) in ch {
                            wd.set(x, y, z, b);
                        }
                    }
                }
                if s.state == St::Alive && wd.get(c.0, c.1, c.2) != gen::CORE {
                    println!("башни: {} — у живой башни {} нет ядра (там {}) — помечена зачищенной", planet_world::get(rank).name, s.site.id, wd.get(c.0, c.1, c.2) >> 4);
                    s.state = St::Cleared;
                    s.admin = true;
                    s.at = now_secs();
                    w.dirty = true;
                }
                if s.state == St::Alive {
                    s.nodes = 0;
                    for (i, n) in s.plan.nodes.iter().enumerate() {
                        if wd.get(n.0, n.1, n.2) == gen::NODE {
                            s.nodes |= 1 << i;
                        }
                    }
                }
            }
        }
        if !w.sites.is_empty() {
            let alive = w.sites.iter().filter(|s| s.alive()).count();
            println!("башни ИИ: {} — мест {}, живых {alive}", planet_world::get(rank).name, w.sites.len());
        }
        worlds.push(w);
    }
    let mut t = sh.towers.lock().unwrap();
    t.worlds = worlds;
    let snap = snapshot(&mut t, false);
    drop(t);
    publish_marks(sh);
    for (path, b) in snap {
        if let Err(e) = write_safe(&path, &b) {
            return Err(format!("{} не записан: {e}", path.display()));
        }
    }
    Ok(())
}

/// --tower-check <папка мира>: без запуска — места по планетам, что отклонено и кого перенесёт. Ничего не пишет.
pub fn check_cli(dir: &str) -> i32 {
    let dirs = crate::world::world_dirs(dir);
    for rank in 0..planet_world::PLANET_COUNT {
        let wid = PLANET_BASE + rank;
        let p = planet_world::get(rank);
        let file = match load_file(&dirs[wid]) {
            Ok(f) => f,
            Err(e) => {
                println!("{}: ОШИБКА {e}", p.name);
                return 1;
            }
        };
        let w = crate::world::World::new(dirs[wid].clone(), crate::world::WorldKind::Planet(rank as u8));
        let modified = w.modified_keys();
        let placed = crate::skills::Placed::load(dirs.clone()).positions(wid);
        let mut stores: Vec<(i32, i32, i32, &'static str)> = crate::chest::Chests::load(dirs.clone()).map.keys().filter(|k| k.0 == wid).map(|k| (k.1, k.2, k.3, "сундук")).collect();
        stores.extend(crate::furnace::Furnaces::load(dirs.clone()).map.keys().filter(|k| k.0 == wid).map(|k| (k.1, k.2, k.3, "печь")));
        let mut sites = Vec::new();
        let mut rej_ids = HashSet::new();
        if let Some(v) = &file {
            for e in v["sites"].as_array().into_iter().flatten() {
                if let Some((r, gx, gz)) = e["id"].as_str().and_then(gen::parse_id) {
                    let cls = e["class"].as_u64().map_or(gen::base_class(r), |c| c as u8);
                    let s = gen::site_at(r, gx, gz, cls);
                    println!("{}: {} класс {} x {} z {} — {} (из файла)", p.name, s.id, s.class, s.x, s.z, e["state"].as_str().unwrap_or("?"));
                    sites.push(s);
                }
            }
            for e in v["rejected"].as_array().into_iter().flatten() {
                if let Some(id) = e["id"].as_str() {
                    rej_ids.insert(id.to_string());
                }
            }
        }
        let (new, rej) = gen::select(rank, &sites, &|id| rej_ids.contains(id), &mut |s| conflict(s, &modified, &placed, &stores));
        for s in &new {
            println!("{}: {} класс {} x {} z {} y {} — новое", p.name, s.id, s.class, s.x, s.z, s.ground);
            for name in crate::accounts::profile_names() {
                if let Some(pr) = crate::accounts::load_profile(&name).filter(|pr| pr.wid == wid) {
                    if inside_danger(s, pr.x, pr.y, pr.z) {
                        println!("    перенесёт игрока {name} ({:.0} {:.0} {:.0})", pr.x, pr.y, pr.z);
                    }
                }
            }
        }
        for (id, why) in rej {
            println!("{}: {id} отклонено — {why}", p.name);
        }
    }
    0
}

// ---------- сообщения ----------

fn zone_pkt(op: u8) -> Buf {
    let mut b = Buf::packet(0x3F);
    b.string(CHANNEL).u8(op);
    b
}

/// ZONES: все места мира (вход, смена мира, зачистка, заражение).
pub fn zones_msg(sh: &Shared, wid: usize) -> Vec<u8> {
    let t = sh.towers.lock().unwrap();
    let list: Vec<&TState> = t.world(wid).map_or(Vec::new(), |w| w.sites.iter().collect());
    let mut b = zone_pkt(0);
    b.u16(list.len() as u16);
    for s in list {
        b.string(&s.site.id).u8(s.site.class).f64(s.site.x as f64 + 0.5).f64(s.site.z as f64 + 0.5).i32(s.site.ground).i32(s.plan.core.1).f32(s.site.info().r as f32).u8(s.alive() as u8);
    }
    b.take()
}

fn state_msg(s: &TState) -> Vec<u8> {
    zone_pkt(1).string(&s.site.id).f32(s.hp.max(0.0) as f32).f32(s.site.info().hp as f32).u8(s.nodes_left() as u8).u8(s.plan.nodes.len() as u8).take()
}

fn inside_msg(id: &str, k: f64) -> Vec<u8> {
    zone_pkt(2).string(id).f32(k as f32).take()
}

fn bar(text: &str) -> Vec<u8> {
    crate::chat_packet(&chat_json(text), 2)
}

fn title(t: &str, sub: &str) -> Vec<Vec<u8>> {
    vec![
        Buf::packet(0x45).varint(2).i32(10).i32(50).i32(10).take(),
        Buf::packet(0x45).varint(1).string(&chat_json(sub)).take(),
        Buf::packet(0x45).varint(0).string(&chat_json(t)).take(),
    ]
}

/// Получатель пакета с мировой точкой: окно по высоте и ближайший образ (вне окна — None).
#[derive(Clone)]
pub(crate) struct Viewer {
    pub(crate) eid: i32,
    pub(crate) name: String,
    pub(crate) wid: usize,
    pub(crate) x: f64,
    pub(crate) y: f64,
    pub(crate) z: f64,
    pub(crate) wy: i32,
    pub(crate) ch: i32,
    pub(crate) gm: u8,
    pub(crate) tx: UnboundedSender<Out>,
    pub(crate) cell: Arc<ZoneCell>,
}

impl Viewer {
    pub(crate) fn frame(&self, x: f64, z: f64) -> crate::Frame {
        crate::Frame::view(self.wid, self.wy, self.x, self.z, x, z)
    }
    pub(crate) fn dist(&self, x: f64, y: f64, z: f64) -> f64 {
        let (dx, dz) = (crate::wrap::delta(self.wid, x, self.x), crate::wrap::delta(self.wid, z, self.z));
        (dx * dx + (y - self.y).powi(2) + dz * dz).sqrt()
    }
    /// клиентский y в окне
    pub(crate) fn cy(&self, y: f64) -> Option<f64> {
        let cy = y - self.wy as f64;
        (0.0..self.ch as f64).contains(&cy).then_some(cy)
    }
    pub(crate) fn send(&self, b: Vec<u8>) {
        send(&self.tx, b);
    }
    pub(crate) fn particles(&self, id: i32, x: f64, y: f64, z: f64, off: f32, n: i32) {
        let f = self.frame(x, z);
        if let Some(cy) = self.cy(y) {
            self.send(Buf::packet(0x2A).i32(id).bool(true).f32(f.x(x) as f32).f32(cy as f32).f32(f.z(z) as f32).f32(off).f32(off).f32(off).f32(0.0).i32(n).take());
        }
    }
    pub(crate) fn sound(&self, name: &str, x: f64, y: f64, z: f64, vol: f32) {
        let f = self.frame(x, z);
        if let Some(cy) = self.cy(y) {
            self.send(Buf::packet(0x29).string(name).i32((f.x(x) * 8.0) as i32).i32((cy * 8.0) as i32).i32((f.z(z) * 8.0) as i32).f32(vol).u8(63).take());
        }
    }
    pub(crate) fn explosion(&self, x: f64, y: f64, z: f64, r: f32, push: (f32, f32, f32)) {
        let f = self.frame(x, z);
        if let Some(cy) = self.cy(y) {
            self.send(Buf::packet(0x27).f32(f.x(x) as f32).f32(cy as f32).f32(f.z(z) as f32).f32(r).i32(0).f32(push.0).f32(push.1).f32(push.2).take());
        }
    }
    pub(crate) fn crack(&self, id: i32, c: (i32, i32, i32), stage: i8) {
        let f = self.frame(c.0 as f64 + 0.5, c.2 as f64 + 0.5);
        let (bx, by, bz) = f.block(c.0, c.1, c.2);
        if (0..self.ch).contains(&by) {
            self.send(Buf::packet(0x25).varint(id).position(bx, by, bz).i8(stage).take());
        }
    }
}

pub(crate) fn viewers(sh: &Shared, wid: Option<usize>) -> Vec<Viewer> {
    sh.players
        .lock()
        .unwrap()
        .iter()
        .filter(|(_, p)| wid.map_or(planet_world::planet_of(p.wid).is_some(), |w| p.wid == w))
        .map(|(e, p)| Viewer { eid: *e, name: p.name.clone(), wid: p.wid, x: p.x, y: p.y, z: p.z, wy: p.wy, ch: p.ch, gm: p.gamemode, tx: p.tx.clone(), cell: p.zone.clone() })
        .collect()
}

/// id «ломающего» для трещины ядра башни.
fn crack_id(rank: usize, idx: usize) -> i32 {
    -2000 - (rank as i32 * 32 + idx as i32)
}

/// ZONES и метки — заново всем в мире (после зачистки и заражения). Вне замка башен.
fn refresh_world(sh: &Shared, wid: usize) {
    publish_marks(sh);
    let m = zones_msg(sh, wid);
    sh.broadcast_world(wid, m, None);
    sh.send_marks_world(wid);
}

/// Метки живых башен по мирам: (id, x, y, z, класс) — копия, которую читает `marks_for` без замка башен.
type MarkRow = (String, f64, f64, f64, u8);

fn marks_cache() -> &'static std::sync::RwLock<HashMap<usize, Vec<MarkRow>>> {
    static M: std::sync::OnceLock<std::sync::RwLock<HashMap<usize, Vec<MarkRow>>>> = std::sync::OnceLock::new();
    M.get_or_init(|| std::sync::RwLock::new(HashMap::new()))
}

/// Обновить копию меток (после старта, зачистки, заражения): снимок под замком башен, запись — после.
fn publish_marks(sh: &Shared) {
    let rows: HashMap<usize, Vec<MarkRow>> = {
        let t = sh.towers.lock().unwrap();
        t.worlds
            .iter()
            .map(|w| {
                let v = w.sites.iter().filter(|s| s.alive()).map(|s| (s.site.id.clone(), s.site.x as f64 + 0.5, s.plan.core.1 as f64, s.site.z as f64 + 0.5, s.site.class)).collect();
                (PLANET_BASE + w.rank, v)
            })
            .collect()
    };
    *marks_cache().write().unwrap() = rows;
}

/// Метки живых башен мира (вид 5) — для `marks_for` (без замка башен).
pub fn alive_marks(wid: usize) -> Vec<crate::ships::Mark> {
    let m = marks_cache().read().unwrap();
    m.get(&wid)
        .into_iter()
        .flatten()
        .map(|(id, x, y, z, cls)| {
            let c = gen::class(*cls);
            crate::ships::Mark {
                id: id.clone(),
                name: format!("{} (класс {})", c.title, c.n),
                pos: [*x, *y, *z],
                r: c.r,
                rgb: 0xFF3355,
                kind: 5,
                info: format!("Заражённая зона радиусом {:.0}. Сломай узлы и ядро — зона очистится.", c.r),
            }
        })
        .collect()
}

// ---------- тикер зоны ----------

struct Seen {
    zone: u64,
    wid: usize,
    entered: Instant,
    acc: f64,
    title_at: Option<Instant>,
    bar_at: Option<Instant>,
    slowed: bool,
}

/// Раз в секунду: зона каждого игрока миров планет (атомики, доза, надписи, частицы, MC189|Zone), STATE и трещины
/// у ядер, сброс прочности ядра, конец замка тайника, повторное заражение.
pub fn spawn_ticker(sh: Arc<Shared>) {
    tokio::spawn(async move {
        let mut t = tokio::time::interval(Duration::from_secs(1));
        let mut seen: HashMap<i32, Seen> = HashMap::new();
        // защита входа: (ник, мир) → когда дана; перезаход в тот же мир за GRACE_ONCE её не повторяет
        let mut graced: HashMap<(String, usize), Instant> = HashMap::new();
        let mut tick = 0u64;
        loop {
            t.tick().await;
            tick += 1;
            let vs = viewers(&sh, None);
            seen.retain(|e, _| vs.iter().any(|v| v.eid == *e));
            graced.retain(|_, t| t.elapsed() < GRACE_ONCE);
            // ушёл из миров планет (смерть → хаб, /space, /hangar, корабль) — атомик зоны в ноль: тикер ниже видит
            // только миры планет
            for p in sh.players.lock().unwrap().values() {
                if planet_world::planet_of(p.wid).is_none() && p.zone.zone.load(Ordering::Relaxed) != 0 {
                    p.zone.zone.store(0, Ordering::Relaxed);
                }
            }
            // под замком башен — только расчёт
            struct Near {
                rank: usize,
                idx: usize,
                id: String,
                class: u8,
                k: f64,
                core: (i32, i32, i32),
                period: f64,
                slow: bool,
            }
            let mut near: Vec<Option<Near>> = Vec::new();
            let mut states: Vec<(usize, (i32, i32, i32), Vec<u8>, i32, i8)> = Vec::new();
            let mut resets: Vec<(usize, usize)> = Vec::new();
            let mut uncrack: Vec<(usize, (i32, i32, i32), i32)> = Vec::new();
            {
                let mut tw = sh.towers.lock().unwrap();
                for v in &vs {
                    let r = planet_world::planet_of(v.wid).unwrap_or(0);
                    let n = tw.world(v.wid).and_then(|w| {
                        best_zone(w, v.x, v.y, v.z).map(|(i, k)| {
                            let s = &w.sites[i];
                            Near { rank: r, idx: i, id: s.site.id.clone(), class: s.site.class, k, core: s.plan.core, period: s.site.info().period, slow: s.site.info().slow }
                        })
                    });
                    near.push(n);
                }
                let now = now_secs();
                for w in tw.worlds.iter_mut() {
                    let wid = PLANET_BASE + w.rank;
                    for (i, s) in w.sites.iter_mut().enumerate() {
                        match s.state {
                            St::Alive => {
                                // прочность: 10 мин без ударов и никого из участников в зоне — полная
                                if s.hp < s.site.info().hp && s.last_hit.is_some_and(|t| t.elapsed() >= HP_RESET) {
                                    let parts = s.participants();
                                    let any_in = vs.iter().any(|v| v.wid == wid && parts.contains(&v.name.to_lowercase()) && k_at(&s.site, v.x, v.y, v.z).is_some());
                                    if !any_in {
                                        s.full_hp();
                                        uncrack.push((wid, s.plan.core, crack_id(w.rank, i)));
                                    }
                                }
                                states.push((wid, s.plan.core, state_msg(s), crack_id(w.rank, i), s.stage()));
                            }
                            St::Cleared => {
                                if s.lock_until.is_some_and(|t| Instant::now() >= t) {
                                    s.lock_until = None;
                                }
                                if now >= s.at + REINFECT_SECS && now >= s.next_try {
                                    let busy = vs.iter().any(|v| v.wid == wid && k_at(&s.site, v.x, v.y, v.z).is_some());
                                    if !busy {
                                        resets.push((w.rank, i));
                                    }
                                }
                            }
                            St::Clearing => {}
                        }
                    }
                }
            }
            // по игрокам — вне замков
            for (v, n) in vs.iter().zip(near) {
                let in_ship = v.cell.in_ship.load(Ordering::Relaxed);
                let fresh = |graced: &mut HashMap<(String, usize), Instant>| {
                    let key = (v.name.to_lowercase(), v.wid);
                    let entered = if graced.contains_key(&key) {
                        Instant::now().checked_sub(ENTRY_GRACE).unwrap_or_else(Instant::now) // перезаход — без защиты
                    } else {
                        graced.insert(key, Instant::now());
                        Instant::now()
                    };
                    Seen { zone: 0, wid: v.wid, entered, acc: 0.0, title_at: None, bar_at: None, slowed: false }
                };
                if !seen.contains_key(&v.eid) {
                    let s = fresh(&mut graced);
                    seen.insert(v.eid, s);
                }
                let e = seen.get_mut(&v.eid).unwrap();
                if e.wid != v.wid {
                    *e = fresh(&mut graced);
                }
                let grace = e.entered.elapsed() < ENTRY_GRACE;
                let Some(n) = n else {
                    // атомик мог остаться от зоны другого мира планеты (переход планета → планета)
                    if e.zone != 0 || v.cell.zone.load(Ordering::Relaxed) != 0 {
                        v.cell.zone.store(0, Ordering::Relaxed);
                        v.send(inside_msg("", 0.0));
                        v.send(bar("§aТы вне заражённой зоны"));
                        if e.slowed {
                            v.send(Buf::packet(0x1E).varint(v.eid).i8(2).take());
                            e.slowed = false;
                        }
                        e.zone = 0;
                    }
                    e.acc = 0.0;
                    continue;
                };
                let z = pack(n.idx, n.class, n.k);
                let rg = ring(n.k);
                let entering = e.zone == 0 || (e.zone & 0xFFFF) != (z & 0xFFFF);
                e.zone = z;
                v.cell.zone.store(z, Ordering::Relaxed);
                let exposed = (v.gm == 0 || v.gm == 2) && !in_ship && !grace && rg >= 2;
                if exposed {
                    e.acc += 1.0;
                    let period = if rg == 3 { n.period } else { 2.0 * n.period };
                    if e.acc >= period {
                        e.acc -= period;
                        v.cell.rad.fetch_add(1, Ordering::Relaxed);
                    }
                } else {
                    e.acc = 0.0;
                }
                v.send(inside_msg(&n.id, n.k));
                if entering && e.title_at.is_none_or(|t| t.elapsed() >= Duration::from_secs(30)) {
                    for b in title("§cЗАРАЖЁННАЯ ЗОНА", &format!("§7Башня ИИ, класс {} — снеси ядро", n.class)) {
                        v.send(b);
                    }
                    e.title_at = Some(Instant::now());
                }
                if entering || e.bar_at.is_none_or(|t| t.elapsed() >= Duration::from_secs(2)) {
                    let d = {
                        let (dx, dz) = (crate::wrap::delta(v.wid, n.core.0 as f64 + 0.5, v.x), crate::wrap::delta(v.wid, n.core.2 as f64 + 0.5, v.z));
                        dx.hypot(dz)
                    };
                    let what = match rg {
                        3 => "сильное",
                        2 => "среднее",
                        _ => "слабое",
                    };
                    let tail = if grace { " §7· защита входа" } else if in_ship { " §7· в корабле не облучает" } else { "" };
                    v.send(bar(&format!("§c⚠ Излучение ИИ ({what}) §7· до ядра {d:.0} б{tail}")));
                    e.bar_at = Some(Instant::now());
                }
                let slow = n.slow && rg == 3 && (v.gm == 0 || v.gm == 2) && !in_ship;
                if slow {
                    v.send(Buf::packet(0x1D).varint(v.eid).i8(2).i8(0).varint(40).bool(true).take());
                    e.slowed = true;
                } else if e.slowed {
                    v.send(Buf::packet(0x1E).varint(v.eid).i8(2).take());
                    e.slowed = false;
                }
                // частицы (видят и старые клиенты): вокруг игрока — красная пыль, у ядра — портал
                if !in_ship {
                    v.particles(30, v.x, v.y + 1.0, v.z, 0.8, 3 + (n.k * 14.0) as i32);
                }
                let c = (n.core.0 as f64 + 0.5, n.core.1 as f64 + 0.5, n.core.2 as f64 + 0.5);
                if v.dist(c.0, c.1, c.2) < 48.0 {
                    v.particles(24, c.0, c.1, c.2, 0.6, 24);
                }
                let _ = n.rank;
            }
            // STATE и трещины ядер — ближе 64
            for (wid, core, msg, cid, stage) in &states {
                let c = (core.0 as f64 + 0.5, core.1 as f64 + 0.5, core.2 as f64 + 0.5);
                for v in vs.iter().filter(|v| v.wid == *wid && v.dist(c.0, c.1, c.2) < 64.0) {
                    v.send(msg.clone());
                    if *stage >= 0 && tick % 2 == 0 {
                        v.crack(*cid, *core, *stage);
                    }
                }
            }
            for (wid, core, cid) in uncrack {
                for v in vs.iter().filter(|v| v.wid == wid) {
                    v.crack(cid, core, -1);
                }
            }
            for (rank, idx) in resets {
                if let Err(why) = reset(&sh, rank, idx, false) {
                    println!("башни: повторное заражение {} отложено: {why}", planet_world::get(rank).name);
                }
            }
            if tick % 30 == 0 {
                save(&sh, false);
            }
        }
    });
}

// ---------- снос ----------

/// Инструмент годен для класса башни: 1–2 — любая кирка (ванильная или своя), 3–4 — лазерный бур или кирка-молот.
pub fn tool_ok(class: u8, held: Option<crate::inventory::Item>) -> bool {
    if let Some((_, st)) = crate::items::held_tool(held) {
        return !st.broken;
    }
    class <= 2 && held.is_some_and(|i| matches!(i.0, 257 | 270 | 274 | 278 | 285))
}

fn tool_hint(class: u8) -> &'static str {
    if class <= 2 {
        "нужна кирка"
    } else {
        "нужен лазерный бур или кирка-молот"
    }
}

/// Скорость инструмента против металла (как у клиента): ванильные кирки, свои — по свойствам.
fn tool_speed(held: Option<crate::inventory::Item>) -> f64 {
    if let Some((_, st)) = crate::items::held_tool(held) {
        return st.spd.max(1.0) as f64;
    }
    match held.map(|i| i.0) {
        Some(270) => 2.0,
        Some(274) => 4.0,
        Some(257) => 6.0,
        Some(278) => 8.0,
        Some(285) => 12.0,
        _ => 1.0,
    }
}

/// Наименьший промежуток между ударами по ядру: 0.8 × время копания 1037 у клиента (твёрдость 5, «металл»).
pub fn min_hit_interval(held: Option<crate::inventory::Item>, mining: u32) -> Duration {
    let haste = crate::skills::haste(mining) as f64;
    let t = 5.0 * 1.5 / (tool_speed(held) * (1.0 + 0.2 * haste));
    Duration::from_secs_f64((0.8 * t).max(0.15))
}

/// Урон по ядру за удар.
/// Узел сломан слишком быстро: с начала копания (статус 0) прошло меньше gap (нет начала — тоже).
fn node_too_fast(since: Option<Duration>, gap: Duration) -> bool {
    since.is_none_or(|d| d < gap)
}

pub fn hit_damage(mining: u32) -> f64 {
    10.0 * (1.0 + (mining.max(1) - 1) as f64 / 100.0)
}

impl crate::Conn {
    /// 0x07: копание блока башни (ядро, узел, тайник). true — обработано, обычная поломка не идёт.
    /// dig_since — когда начато копание этого блока (статус 0), для статуса 2.
    pub fn tower_dig(&mut self, x: i32, y: i32, z: i32, creative: bool, dig_since: Option<Instant>) -> bool {
        let wid = self.wid;
        let Some(rank) = planet_world::planet_of(wid) else { return false };
        let core = gen::core_at(wid, x, y, z);
        let node = gen::node_at(wid, x, y, z);
        if core.is_none() && node.is_none() {
            return false;
        }
        // приключение и наблюдатель блоки не ломают — и башню тоже (общая проверка ниже вернёт блок)
        if self.gamemode == 2 || self.gamemode == 3 {
            return false;
        }
        let b = self.sh.worlds[wid].lock().unwrap().get(x, y, z);
        let name = self.name.to_lowercase();
        if let Some(idx) = core {
            let (state, class, nodes, locked) = {
                let t = self.sh.towers.lock().unwrap();
                match t.world(wid).and_then(|w| w.sites.get(idx)) {
                    Some(s) => (s.state, s.site.class, s.nodes_left(), s.lock_until.is_some_and(|t| Instant::now() < t) && !s.by.contains(&name)),
                    None => return false,
                }
            };
            // тайник первые 5 минут: ломать (и рассыпать) — только участникам
            if state == St::Cleared {
                if b >> 4 == chest::BLOCK && locked && !creative {
                    self.resync_block(x, y, z);
                    self.msg("§cТайник открыт только участникам зачистки");
                    return true;
                }
                return false;
            }
            if b != gen::CORE && state == St::Alive {
                return false; // ядра уже нет (рассинхрон) — обычный блок
            }
            if self.ship.is_some() {
                self.resync_block(x, y, z);
                return true;
            }
            if creative {
                self.resync_block(x, y, z);
                self.msg("§cЯдро башни ИИ ломают ударами в выживании (оператору — /tower clear)");
                return true;
            }
            if state != St::Alive {
                self.resync_block(x, y, z);
                return true;
            }
            let held = self.inv.held(self.held);
            if !tool_ok(class, held) {
                self.resync_block(x, y, z);
                self.msg(&format!("§cЯдро не поддаётся — {}", tool_hint(class)));
                return true;
            }
            if nodes > 0 {
                self.resync_block(x, y, z);
                self.msg(&format!("§cЯдро под щитом: узлов осталось {nodes}"));
                return true;
            }
            let mining = self.skill_level("mining");
            let gap = min_hit_interval(held, mining);
            let fast = self.core_hit_at.is_some_and(|t| t.elapsed() < gap) || dig_since.is_some_and(|t| t.elapsed() < gap);
            if fast {
                self.resync_block(x, y, z);
                return true;
            }
            self.core_hit_at = Some(Instant::now());
            self.core_hit(rank, idx, mining);
            self.resync_block(x, y, z);
            return true;
        }
        if let Some((idx, _)) = node {
            if b != gen::NODE || creative {
                return false;
            }
            let (alive, class) = {
                let t = self.sh.towers.lock().unwrap();
                match t.world(wid).and_then(|w| w.sites.get(idx)) {
                    Some(s) => (s.state == St::Alive, s.site.class),
                    None => return false,
                }
            };
            if !alive {
                return false;
            }
            if self.ship.is_some() {
                self.resync_block(x, y, z);
                return true;
            }
            let held = self.inv.held(self.held);
            if !tool_ok(class, held) {
                self.resync_block(x, y, z);
                self.msg(&format!("§cУзел не поддаётся — {}", tool_hint(class)));
                return true;
            }
            // узел (прочность 5) — не быстрее клиента, как удар по ядру: иначе подменённый клиент снесёт все узлы разом
            if node_too_fast(dig_since.map(|t| t.elapsed()), min_hit_interval(held, self.skill_level("mining"))) {
                self.resync_block(x, y, z);
                return true;
            }
            return false; // обычная добыча; учёт — on_block_changed
        }
        false
    }

    /// Удар по ядру (проверки уже пройдены).
    fn core_hit(&mut self, rank: usize, idx: usize, mining: u32) {
        let wid = self.wid;
        let name = self.name.to_lowercase();
        let dmg = hit_damage(mining);
        let res = {
            let mut t = self.sh.towers.lock().unwrap();
            let Some(s) = t.world_mut(wid).and_then(|w| w.sites.get_mut(idx)) else { return };
            if s.state != St::Alive {
                return;
            }
            let max = s.site.info().hp;
            let taken = dmg.min(s.hp.max(0.0));
            s.hp -= dmg;
            *s.dmg.entry(name.clone()).or_default() += taken;
            *s.bank.entry(name.clone()).or_default() += 8;
            s.last_hit = Some(Instant::now());
            let quarter = (((1.0 - s.hp.max(0.0) / max) * 4.0).floor() as u8).min(4);
            let kick = quarter > s.kicks;
            s.kicks = s.kicks.max(quarter);
            (s.hp, s.stage(), s.plan.core, state_msg(s), kick && s.hp > 0.0, s.site.id.clone())
        };
        let (hp, stage, core, msg, kick, id) = res;
        if self.survival() {
            let _ = self.wear_tool();
            self.inv_changed();
        }
        let vs = viewers(&self.sh, Some(wid));
        let c = (core.0 as f64 + 0.5, core.1 as f64 + 0.5, core.2 as f64 + 0.5);
        for v in vs.iter().filter(|v| v.dist(c.0, c.1, c.2) < 64.0) {
            v.crack(crack_id(rank, idx), core, stage.max(0));
            v.send(msg.clone());
            v.sound("dig.stone", c.0, c.1, c.2, 1.0);
        }
        if kick {
            // «отдача» на каждой четверти: взрыв без блоков, ближе 6 в выживании — 2 ед. и отброс
            for v in vs.iter().filter(|v| v.dist(c.0, c.1, c.2) < 96.0) {
                let close = v.dist(c.0, c.1, c.2) < 6.0 && (v.gm == 0 || v.gm == 2);
                let push = if close {
                    let (dx, dz) = (crate::wrap::delta(wid, v.x, c.0), crate::wrap::delta(wid, v.z, c.2));
                    let l = dx.hypot(dz).max(0.5);
                    ((dx / l * 0.9) as f32, 0.45f32, (dz / l * 0.9) as f32)
                } else {
                    (0.0, 0.0, 0.0)
                };
                v.explosion(c.0, c.1, c.2, 2.0, push);
                v.sound("random.explode", c.0, c.1, c.2, 2.0);
                if close {
                    if let Some(p) = self.sh.players.lock().unwrap().get_mut(&v.eid) {
                        p.pending.push(crate::modules::Pending::Damage(2.0, "погиб у ядра башни ИИ".into()));
                    }
                }
            }
        }
        emit(&self.sh, TowerEvent::CoreHit { id, by: self.name.clone(), hp: hp.max(0.0) });
        if hp <= 0.0 {
            let sh = self.sh.clone();
            clear(&sh, rank, idx, false);
        }
    }
}

/// Блок мира планеты изменился (apply_block / apply_bulk, вне замков): узел сломан — маска, жила гаснет, копилка.
pub fn on_block_changed(sh: &Shared, wid: usize, x: i32, y: i32, z: i32, old: BlockState, new: BlockState, by: Option<i32>) {
    if old != gen::NODE || new == gen::NODE {
        return;
    }
    let Some(rank) = planet_world::planet_of(wid) else { return };
    let Some((idx, k)) = gen::node_at(wid, x, y, z) else { return };
    let who = by.and_then(|e| sh.players.lock().unwrap().get(&e).map(|p| (p.name.clone(), p.gamemode)));
    let res = {
        let mut t = sh.towers.lock().unwrap();
        let Some(s) = t.world_mut(wid).and_then(|w| w.sites.get_mut(idx)) else { return };
        if s.state != St::Alive || s.nodes & (1 << k) == 0 {
            return;
        }
        s.nodes &= !(1 << k);
        if let Some((n, gm)) = &who {
            if *gm == 0 || *gm == 2 {
                let n = n.to_lowercase();
                s.node_by.insert(n.clone());
                *s.bank.entry(n).or_default() += 60;
            }
        }
        (s.plan.conduits.get(k).cloned().unwrap_or_default(), s.site.id.clone(), state_msg(s), s.plan.core)
    };
    let (line, id, msg, core) = res;
    // жила гаснет: 1039 → 1038 там, где она ещё стоит
    let cur: Vec<(i32, i32, i32)> = {
        let w = sh.worlds[wid].lock().unwrap();
        line.into_iter().filter(|c| w.get(c.0, c.1, c.2) == gen::CONDUIT).collect()
    };
    with_write(|| {
        for c in cur {
            crate::apply_block(sh, wid, c.0, c.1, c.2, gen::PLATE, None);
        }
    });
    let c = (core.0 as f64 + 0.5, core.1 as f64 + 0.5, core.2 as f64 + 0.5);
    for v in viewers(sh, Some(wid)).iter().filter(|v| v.dist(c.0, c.1, c.2) < 96.0) {
        v.sound("random.fizz", x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5, 1.0);
        v.send(msg.clone());
    }
    let _ = rank;
    emit(sh, TowerEvent::NodeBroken { id, by: who.map(|w| w.0).unwrap_or_default() });
}

/// Тайник зачищенной башни закрыт для ника name ещё столько секунд (None — открыт).
pub fn chest_lock(sh: &Shared, wid: usize, x: i32, y: i32, z: i32, name: &str) -> Option<u64> {
    let idx = gen::core_at(wid, x, y, z)?;
    let t = sh.towers.lock().unwrap();
    let s = t.world(wid)?.sites.get(idx)?;
    let until = s.lock_until?;
    let left = until.checked_duration_since(Instant::now())?;
    (s.state == St::Cleared && !s.by.contains(&name.to_lowercase())).then(|| left.as_secs() + 1)
}

/// Зачистка (прочность 0 или /tower clear): ядро → сундук-тайник, «смерть» башни, опыт участникам, ZONES и метки.
pub fn clear(sh: &Arc<Shared>, rank: usize, idx: usize, admin: bool) {
    let wid = PLANET_BASE + rank;
    // 1. Clearing: защита ядра держится, снимок участников
    let snap = {
        let mut t = sh.towers.lock().unwrap();
        let Some(s) = t.world_mut(wid).and_then(|w| w.sites.get_mut(idx)) else { return };
        if s.state != St::Alive {
            return;
        }
        s.state = St::Clearing;
        let parts = if admin { Vec::new() } else { s.participants() };
        let max = s.site.info().hp;
        let cap = 8 * ((max / 10.0).ceil() as u64) + 60 * s.plan.nodes.len() as u64;
        let bank: Vec<(String, u64)> = parts.iter().map(|n| (n.clone(), s.bank.get(n).copied().unwrap_or(0).min(cap))).collect();
        (s.site.clone(), s.plan.clone(), s.infection, bank)
    };
    let (site, plan, infection, bank) = snap;
    let core = plan.core;
    // 2. ядро → сундук с лутом tower:<класс>; оставшиеся узлы — убрать
    let seed = crate::space::h3_of(core.0 as i64, core.1 as i64, core.2 as i64, site.seed ^ 0x544F ^ infection as u64);
    with_write(|| {
        crate::apply_block(sh, wid, core.0, core.1, core.2, block(chest::BLOCK, 2), None);
    });
    sh.chests.lock().unwrap().set_pending((wid, core.0, core.1, core.2), &format!("tower:{}", site.class), seed);
    chest::save_shared(&sh.chests, false);
    let nodes_left: Vec<(i32, i32, i32)> = {
        let w = sh.worlds[wid].lock().unwrap();
        plan.nodes.iter().copied().filter(|n| w.get(n.0, n.1, n.2) == gen::NODE).collect()
    };
    with_write(|| {
        for n in nodes_left {
            crate::apply_block(sh, wid, n.0, n.1, n.2, AIR, None);
        }
    });
    // 3. Cleared
    let by: Vec<String> = bank.iter().map(|e| e.0.clone()).collect();
    {
        let mut t = sh.towers.lock().unwrap();
        if let Some(w) = t.world_mut(wid) {
            w.dirty = true;
            if let Some(s) = w.sites.get_mut(idx) {
                s.state = St::Cleared;
                s.at = now_secs();
                s.by = by.clone();
                s.admin = admin;
                s.lock_until = (!admin).then(|| Instant::now() + Duration::from_secs(LOCK_SECS));
                s.next_try = 0;
                s.wait = None;
                s.full_hp();
                s.nodes = 0;
            }
        }
    }
    save(sh, false);
    // 4. опыт участникам в этом мире: копилка + за зачистку
    let online: HashMap<String, i32> = sh.players.lock().unwrap().iter().filter(|(_, p)| p.wid == wid).map(|(e, p)| (p.name.to_lowercase(), *e)).collect();
    let cls = site.class as u64;
    let mut names = Vec::new();
    for (n, b) in &bank {
        if let Some(&e) = online.get(n) {
            sh.add_xp(e, "mining", b + 300 * cls);
            sh.add_xp(e, "endurance", 100 * cls);
        }
        names.push(sh.players.lock().unwrap().get(online.get(n).unwrap_or(&-1)).map_or(n.clone(), |p| p.name.clone()));
    }
    let pname = planet_world::get(rank).name;
    if admin {
        sh.broadcast_world(wid, crate::chat_packet(&chat_json(&format!("§7{} (класс {}) на {pname} зачищена оператором", site.info().title, site.class)), 0), None);
    } else {
        sh.broadcast_world(wid, crate::chat_packet(&chat_json(&format!("§a{} (класс {}) на {pname} зачищена: {}", site.info().title, site.class, names.join(", "))), 0), None);
    }
    let vs = viewers(sh, Some(wid));
    for v in vs.iter().filter(|v| k_at(&site, v.x, v.y, v.z).is_some()) {
        for b in title("§aЗона очищена", &format!("§7{} снесена", site.info().title)) {
            v.send(b);
        }
        v.crack(crack_id(rank, idx), core, -1);
    }
    refresh_world(sh, wid);
    emit(sh, TowerEvent::Cleared { id: site.id.clone(), by: names });
    // 5. «смерть» башни: взрывы по шпилю снизу вверх, потом полосы и стекло гаснут
    let sh2 = sh.clone();
    tokio::spawn(async move {
        let (x, z) = (site.x as f64 + 0.5, site.z as f64 + 0.5);
        for step in 0..6 {
            tokio::time::sleep(Duration::from_millis(450)).await;
            let y = site.ground as f64 + 2.0 + (site.top() - site.ground) as f64 * step as f64 / 5.0;
            for v in viewers(&sh2, Some(wid)).iter().filter(|v| v.dist(x, y, z) < 160.0) {
                v.explosion(x, y, z, 2.5, (0.0, 0.0, 0.0));
                v.sound("random.explode", x, y, z, 3.0);
            }
        }
        // за время взрывов башню могли снова заразить (/tower reset) — тогда не гасить
        let still = sh2.towers.lock().unwrap().world(wid).and_then(|w| w.sites.get(idx)).is_some_and(|s| s.state == St::Cleared);
        if !still {
            return;
        }
        let mut ch: Vec<(i32, i32, i32, BlockState)> = Vec::new();
        {
            let w = sh2.worlds[wid].lock().unwrap();
            for c in plan.stripes.iter().chain(plan.conduits.iter().flatten()) {
                if w.get(c.0, c.1, c.2) == gen::CONDUIT {
                    ch.push((c.0, c.1, c.2, gen::PLATE));
                }
            }
            for c in &plan.glass {
                if w.get(c.0, c.1, c.2) == gen::RED_GLASS {
                    ch.push((c.0, c.1, c.2, gen::GLASS));
                }
            }
        }
        with_write(|| {
            for (x, y, z, b) in ch {
                crate::apply_block(&sh2, wid, x, y, z, b, None);
            }
        });
    });
}

/// Повторное заражение (тикер через 3 суток или /tower reset): ядро и узлы на место, жилы, полосы и стекло — только
/// там, где стоит то, во что их превратила «смерть». Чужие блоки не перезаписываются.
pub fn reset(sh: &Arc<Shared>, rank: usize, idx: usize, admin: bool) -> Result<(), String> {
    let wid = PLANET_BASE + rank;
    // сразу Clearing (под тем же замком, что и проверка): ядро под защитой, пока ставятся блоки, и второй reset
    // (тикер и /tower reset разом) не пройдёт
    let (plan, id) = {
        let mut t = sh.towers.lock().unwrap();
        let s = t.world_mut(wid).and_then(|w| w.sites.get_mut(idx)).ok_or("нет такого места")?;
        if s.state != St::Cleared {
            return Err("башня и так жива".into());
        }
        s.state = St::Clearing;
        (s.plan.clone(), s.site.id.clone())
    };
    let core = plan.core;
    let key = (wid, core.0, core.1, core.2);
    let cb = sh.worlds[wid].lock().unwrap().get(core.0, core.1, core.2);
    let busy = if cb == AIR {
        None
    } else if cb >> 4 == chest::BLOCK {
        let c = sh.chests.lock().unwrap();
        c.map.get(&chest::norm(key)).is_some_and(|c| !c.is_empty()).then(|| "в тайнике остались вещи".to_string())
    } else {
        Some(format!("занято ядро (блок {})", cb >> 4))
    };
    if let Some(why) = busy {
        let mut t = sh.towers.lock().unwrap();
        if let Some(w) = t.world_mut(wid) {
            w.dirty = true;
            if let Some(s) = w.sites.get_mut(idx) {
                s.state = St::Cleared;
                s.wait = Some(why.clone());
                if !admin {
                    s.next_try = now_secs() + RETRY_SECS;
                }
            }
        }
        return Err(why);
    }
    let mut ch: Vec<(i32, i32, i32, BlockState)> = vec![(core.0, core.1, core.2, gen::CORE)];
    {
        let w = sh.worlds[wid].lock().unwrap();
        for n in &plan.nodes {
            let b = w.get(n.0, n.1, n.2);
            if b == AIR || b == gen::NODE {
                ch.push((n.0, n.1, n.2, gen::NODE));
            }
        }
        for c in plan.stripes.iter().chain(plan.conduits.iter().flatten()) {
            if w.get(c.0, c.1, c.2) == gen::PLATE {
                ch.push((c.0, c.1, c.2, gen::CONDUIT));
            }
        }
        for c in &plan.glass {
            if w.get(c.0, c.1, c.2) == gen::GLASS {
                ch.push((c.0, c.1, c.2, gen::RED_GLASS));
            }
        }
    }
    with_write(|| {
        for (x, y, z, b) in &ch {
            crate::apply_block(sh, wid, *x, *y, *z, *b, None);
        }
    });
    {
        let w = sh.worlds[wid].lock().unwrap();
        let mut t = sh.towers.lock().unwrap();
        if let Some(wt) = t.world_mut(wid) {
            wt.dirty = true;
            if let Some(s) = wt.sites.get_mut(idx) {
                s.state = St::Alive;
                s.infection += 1;
                s.full_hp();
                s.lock_until = None;
                s.wait = None;
                s.next_try = 0;
                s.by.clear();
                s.admin = false;
                s.nodes = 0;
                for (i, n) in s.plan.nodes.iter().enumerate() {
                    if w.get(n.0, n.1, n.2) == gen::NODE {
                        s.nodes |= 1 << i;
                    }
                }
            }
        }
    }
    save(sh, false);
    refresh_world(sh, wid);
    sh.broadcast_world(wid, crate::chat_packet(&chat_json(&format!("§cБашня ИИ снова заражает {}", planet_world::title(rank))), 0), None);
    emit(sh, TowerEvent::Reset { id });
    Ok(())
}

// ---------- команды ----------

pub fn tower_perm(_args: &[&str]) -> Option<&'static str> {
    Some("towers.admin")
}

impl crate::Conn {
    /// Место по id или ближайшее к игроку в его мире планеты.
    fn tower_pick(&self, id: Option<&str>) -> Option<(usize, usize, f64)> {
        let t = self.sh.towers.lock().unwrap();
        let (x, _, z) = self.cur_pos();
        if let Some(id) = id {
            for w in &t.worlds {
                if let Some(i) = w.sites.iter().position(|s| s.site.id.eq_ignore_ascii_case(id)) {
                    return Some((w.rank, i, 0.0));
                }
            }
            return None;
        }
        let w = t.world(self.wid)?;
        let p = planet_world::get(w.rank);
        w.sites.iter().enumerate().map(|(i, s)| (w.rank, i, gen::wdist(p, x, z, s.site.x as f64 + 0.5, s.site.z as f64 + 0.5))).min_by(|a, b| a.2.total_cmp(&b.2))
    }

    pub fn tower_command(&mut self, args: &[&str]) {
        let sub = args.first().copied().unwrap_or("");
        match sub {
            "list" => {
                let want = args.get(1).and_then(|n| planet_world::by_name(n)).or_else(|| planet_world::planet_of(self.wid));
                let lines: Vec<String> = {
                    let t = self.sh.towers.lock().unwrap();
                    let now = now_secs();
                    t.worlds
                        .iter()
                        .filter(|w| want.is_none_or(|r| r == w.rank))
                        .flat_map(|w| {
                            let mut v: Vec<String> = w
                                .sites
                                .iter()
                                .map(|s| {
                                    let st = match s.state {
                                        St::Alive => format!("§cжива§7, узлы {}/{}, прочность {:.0}/{:.0}", s.nodes_left(), s.plan.nodes.len(), s.hp.max(0.0), s.site.info().hp),
                                        St::Clearing => "§eзачищается".into(),
                                        St::Cleared => {
                                            let left = (s.at + REINFECT_SECS).max(s.next_try).saturating_sub(now) / 3600;
                                            let who = if s.admin { "оператор".to_string() } else { s.by.join(", ") };
                                            match &s.wait {
                                                Some(w) => format!("§aзачищена§7 ({who}) · ждёт: {w}"),
                                                None => format!("§aзачищена§7 ({who}) · заражение через {left} ч"),
                                            }
                                        }
                                    };
                                    format!("§7{} {}: {} класс {} x {} z {} y {} — {st}", planet_world::get(w.rank).name, s.site.id, s.site.info().title, s.site.class, s.site.x, s.site.z, s.site.ground)
                                })
                                .collect();
                            for (id, why) in w.rejected.iter().take(5) {
                                v.push(format!("§8{} {id}: отклонено — {why}", planet_world::get(w.rank).name));
                            }
                            v
                        })
                        .collect()
                };
                if lines.is_empty() {
                    self.msg("§7Башен нет (на Гее их не бывает)");
                }
                for l in lines {
                    self.msg(&l);
                }
            }
            "near" | "tp" | "hp" | "clear" | "reset" => {
                let (id, n) = match sub {
                    "hp" => (args.get(2).copied(), args.get(1).and_then(|v| v.parse::<f64>().ok()).filter(|v| v.is_finite())),
                    _ => (args.get(1).copied(), None),
                };
                if id.is_none() && planet_world::planet_of(self.wid).is_none() {
                    return self.msg("§cБашни — в мирах планет: /planet tp <имя>, или укажи id (/tower list <планета>)");
                }
                let Some((rank, idx, d)) = self.tower_pick(id) else { return self.msg("§cТакой башни нет (/tower list)") };
                let (site, core, state, nodes) = {
                    let t = self.sh.towers.lock().unwrap();
                    let s = &t.worlds.iter().find(|w| w.rank == rank).unwrap().sites[idx];
                    (s.site.clone(), s.plan.core, s.state, s.plan.nodes.clone())
                };
                let wid = site.wid();
                match sub {
                    "near" => {
                        let here = |x: i32, z: i32| if wid == self.wid { self.near_me(x as f64 + 0.5, z as f64 + 0.5) } else { (x as f64 + 0.5, z as f64 + 0.5) };
                        let (cx, cz) = here(core.0, core.2);
                        let ns: Vec<String> = nodes
                            .iter()
                            .map(|n| {
                                let (x, z) = here(n.0, n.2);
                                format!("узел {} {} {}", x.floor() as i32, n.1, z.floor() as i32)
                            })
                            .collect();
                        self.msg(&format!(
                            "§aБашня ИИ: {} {} (класс {}), ядро x {} y {} z {}, до неё {d:.0} блоков, {}. {}",
                            site.id,
                            site.info().title,
                            site.class,
                            cx.floor() as i32,
                            core.1,
                            cz.floor() as i32,
                            if state == St::Cleared { "зачищена" } else { "жива" },
                            ns.join("; ")
                        ));
                    }
                    "tp" => {
                        let p = planet_world::get(rank);
                        let tx = site.x + site.info().base / 2 + 7;
                        let ty = p.column_h(tx, site.z).0.max(site.ground) + 2;
                        if self.gamemode != 1 && self.gamemode != 3 {
                            self.set_gamemode(1);
                        }
                        if wid != self.wid {
                            self.go_world(wid, (tx as f64 + 0.5, ty as f64, site.z as f64 + 0.5, 90.0, 0.0));
                        } else {
                            let (x, z) = self.near_me(tx as f64 + 0.5, site.z as f64 + 0.5);
                            self.teleport_world(x, ty as f64, z, 90.0, 0.0);
                        }
                        self.msg(&format!("§aТелепорт к башне ИИ {} (класс {}), ядро x {} z {}, ты на y {ty}", site.id, site.class, core.0, core.2));
                    }
                    "hp" => {
                        let Some(n) = n else { return self.msg("§c/tower hp <прочность> [id]") };
                        let m = {
                            let mut t = self.sh.towers.lock().unwrap();
                            let s = &mut t.worlds.iter_mut().find(|w| w.rank == rank).unwrap().sites[idx];
                            if s.state != St::Alive {
                                None
                            } else {
                                s.hp = n.clamp(1.0, s.site.info().hp);
                                Some(state_msg(s))
                            }
                        };
                        match m {
                            Some(m) => {
                                self.send(m);
                                self.msg(&format!("§aПрочность ядра {}: {n:.0}", site.id));
                            }
                            None => self.msg("§cБашня уже зачищена"),
                        }
                    }
                    "clear" => {
                        if state != St::Alive {
                            return self.msg("§cБашня уже зачищена");
                        }
                        let sh = self.sh.clone();
                        clear(&sh, rank, idx, true);
                        self.msg(&format!("§aБашня {} зачищена (без опыта)", site.id));
                    }
                    _ => {
                        let sh = self.sh.clone();
                        match reset(&sh, rank, idx, true) {
                            Ok(()) => self.msg(&format!("§aБашня {} снова жива (повторное заражение)", site.id)),
                            Err(why) => self.msg(&format!("§cНе заразить {}: {why}", site.id)),
                        }
                    }
                }
            }
            _ => self.msg("§7/tower list [планета] | near | tp [id] | hp <n> [id] | clear [id] | reset [id]"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn site(rank: usize) -> TowerSite {
        gen::winners(rank).into_iter().next().unwrap()
    }

    #[test]
    fn zone_strength_rings_seam_and_height() {
        let s = site(2);
        let p = planet_world::get(2);
        let (cx, cz) = (s.x as f64 + 0.5, s.z as f64 + 0.5);
        let g = s.ground as f64;
        assert!((k_at(&s, cx, g, cz).unwrap() - 1.0).abs() < 1e-9);
        let r = s.info().r;
        assert!(k_at(&s, cx + r + 0.1, g, cz).is_none());
        assert!((k_at(&s, cx + r * 0.5, g, cz).unwrap() - 0.5).abs() < 1e-6);
        assert_eq!(ring(k_at(&s, cx + r * 0.9, g, cz).unwrap()), 1);
        assert_eq!(ring(k_at(&s, cx + r * 0.5, g, cz).unwrap()), 2);
        assert_eq!(ring(k_at(&s, cx + 3.0, g, cz).unwrap()), 3);
        // другой образ мира — та же сила
        assert_eq!(k_at(&s, cx + p.w as f64 + 10.0, g, cz - 3.0 * p.w as f64), k_at(&s, cx + 10.0, g, cz));
        // по высоте: ниже −64 и выше +192 — вне
        assert!(k_at(&s, cx, g - 65.0, cz).is_none());
        assert!(k_at(&s, cx, g + 191.0, cz).is_some());
        assert!(k_at(&s, cx, g + 193.0, cz).is_none());
        assert!(k_at(&s, f64::NAN, g, cz).is_none());
        // атомик: класс и k
        let z = pack(3, 2, 0.75);
        assert!((unpack_k(z) - 0.75).abs() < 1e-3);
        assert_eq!(z & 0xFFFF, 3);
        assert_eq!(unpack_k(0), 0.0);
    }

    #[test]
    fn tools_by_class_and_hit_rate() {
        let iron = Some((257i16, 1u8, 0i16, 0u64));
        assert!(tool_ok(1, iron) && tool_ok(2, iron));
        assert!(!tool_ok(3, iron));
        assert!(!tool_ok(1, None) && !tool_ok(1, Some((1, 1, 0, 0))));
        let reg = crate::items::get();
        let laser = reg.by_key("laser_drill").unwrap().id;
        let it = Some((laser, 1u8, 0i16, 0u64));
        assert!(tool_ok(3, it) && tool_ok(4, it) && tool_ok(1, it));
        // сломанный свой инструмент не годится
        assert!(!tool_ok(4, Some((laser, 1, 30000, 0))));
        // железная кирка: 5 × 1.5 / 6 = 1.25 с у клиента → 1.0 с между ударами
        let g = min_hit_interval(iron, 1).as_secs_f64();
        assert!((g - 1.0).abs() < 1e-6, "{g}");
        assert!(min_hit_interval(iron, 80) < min_hit_interval(iron, 1));
        assert!(min_hit_interval(it, 1) < min_hit_interval(iron, 1));
        assert_eq!(hit_damage(1), 10.0);
        assert!((hit_damage(51) - 15.0).abs() < 1e-9);
    }

    #[test]
    fn participants_need_five_percent_or_a_node() {
        let s = site(1);
        let pl = Arc::new(gen::plan(&s));
        let mut t = TState::new(s, pl);
        let max = t.site.info().hp;
        t.dmg.insert("a".into(), max * 0.05);
        t.dmg.insert("b".into(), max * 0.04);
        t.node_by.insert("c".into());
        assert_eq!(t.participants(), vec!["a".to_string(), "c".to_string()]);
        t.hp = max * 0.55;
        assert_eq!(t.stage(), 4);
        t.full_hp();
        assert_eq!(t.stage(), -1);
        assert!(t.participants().is_empty());
    }

    #[test]
    fn conflicts_by_cube_placed_and_store() {
        let s = site(3);
        let (cx, cz) = (s.x, s.z);
        let r = s.info().r as i32;
        // изменённый куб в R+16 → отказ; далеко или выше зоны — нет
        assert!(conflict(&s, &[((cx + r) >> 4, s.ground >> 4, cz >> 4)], &[], &[]).is_some());
        assert!(conflict(&s, &[((cx + r + 60) >> 4, s.ground >> 4, cz >> 4)], &[], &[]).is_none());
        assert!(conflict(&s, &[(cx >> 4, (s.ground + 300) >> 4, cz >> 4)], &[], &[]).is_none());
        assert!(conflict(&s, &[], &[(cx + 5, s.ground + 1, cz)], &[]).unwrap().contains("поставленный"));
        assert!(conflict(&s, &[], &[], &[(cx - 20, s.ground, cz + 3, "сундук")]).unwrap().contains("сундук"));
        // сверка уступает место следующему кандидату
        let rank = 3;
        let first = gen::winners(rank);
        let block_first = |t: &TowerSite| (t.id == first[0].id).then(|| "занято".to_string());
        let mut f = block_first;
        let (got, rej) = gen::select(rank, &[], &|_| false, &mut f);
        assert_eq!(rej.len(), 1);
        assert!(!got.iter().any(|t| t.id == first[0].id));
        assert!(got.len() + 1 >= gen::COUNTS[rank]);
    }

    fn tmp(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("mc189-towers-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn file_backup_and_corruption() {
        let d = tmp("file");
        assert_eq!(load_file(&d), Ok(None));
        let s = site(1);
        let w = WT { rank: 1, dir: d.clone(), sites: vec![TState::new(s.clone(), Arc::new(gen::plan(&s)))], rejected: vec![("t1_0_0".into(), "изменённый куб 1,2,3".into())], dirty: true };
        let b = serde_json::to_vec_pretty(&to_json(&w)).unwrap();
        write_safe(&d.join("towers.json"), &b).unwrap();
        write_safe(&d.join("towers.json"), &b).unwrap(); // второй раз — есть .bak
        assert!(d.join("towers.json.bak").exists());
        let v = load_file(&d).unwrap().unwrap();
        assert_eq!(v["sites"][0]["id"], json!(s.id));
        assert_eq!(v["layout"], json!(gen::LAYOUT_VERSION));
        // битый файл → копия
        std::fs::write(d.join("towers.json"), b"{oops").unwrap();
        assert_eq!(load_file(&d).unwrap().unwrap()["sites"][0]["id"], json!(s.id));
        // битые оба → ошибка старта
        std::fs::write(d.join("towers.json.bak"), b"nope").unwrap();
        assert!(load_file(&d).is_err());
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn recorded_sites_do_not_move() {
        // место из файла восстанавливается по id и классу, что бы ни выбрал генератор сейчас
        let s = site(8);
        let (r, gx, gz) = gen::parse_id(&s.id).unwrap();
        assert_eq!(gen::site_at(r, gx, gz, s.class), s);
        assert_eq!(gen::parse_id("t9_1_1"), None);
        assert_eq!(gen::parse_id("x1_1_1"), None);
        assert_eq!(gen::parse_id("t1_1_1_1"), None);
    }

    /// Атомик зоны после ухода с планеты (смерть → хаб в космосе) не блокирует восстановление здоровья.
    #[test]
    fn zone_k_only_on_planets() {
        let z = pack(0, 3, 0.9);
        assert!((zone_k(PLANET_BASE + 1, z) - 0.9).abs() < 1e-3);
        assert_eq!(zone_k(crate::SPACE, z), 0.0);
        assert_eq!(zone_k(0, z), 0.0);
        assert_eq!(zone_k(crate::BUILD, z), 0.0);
    }

    /// Замок тайника переживает перезапуск: towers.json хранит абсолютное время, истёкший не восстанавливается.
    #[test]
    fn chest_lock_survives_restart() {
        let s = site(1);
        let mut st = TState::new(s.clone(), Arc::new(gen::plan(&s)));
        st.state = St::Cleared;
        st.lock_until = Some(Instant::now() + Duration::from_secs(200));
        let w = WT { rank: 1, dir: PathBuf::new(), sites: vec![st], rejected: vec![], dirty: false };
        let v = to_json(&w);
        let e = &v["sites"][0];
        let until = e["lock_until"].as_u64().expect("lock_until в файле");
        let now = now_secs();
        assert!((now + 199..=now + 202).contains(&until), "{until} vs {now}");
        let back = lock_from(e, now).expect("замок восстановлен");
        let left = back.checked_duration_since(Instant::now()).unwrap().as_secs();
        assert!((195..=202).contains(&left), "{left}");
        assert!(lock_from(e, until).is_none(), "истёк — нет замка");
        assert!(lock_from(&json!({"state": "cleared"}), now).is_none());
        // без замка (оператор) — поля нет
        let mut w = w;
        w.sites[0].lock_until = None;
        assert!(to_json(&w)["sites"][0].get("lock_until").is_none());
    }

    /// Зачищенная башня с ядром в мире (сбой до сохранения мира): ядро → сундук, узлы → воздух, жилы и стекло гаснут.
    #[test]
    fn cleared_tower_with_core_is_repaired() {
        let s = site(2);
        let plan = gen::plan(&s);
        let mut m: HashMap<(i32, i32, i32), BlockState> = HashMap::new();
        m.insert(plan.core, gen::CORE);
        for n in &plan.nodes {
            m.insert(*n, gen::NODE);
        }
        if let Some(c) = plan.stripes.first() {
            m.insert(*c, gen::CONDUIT);
        }
        if let Some(c) = plan.glass.first() {
            m.insert(*c, gen::RED_GLASS);
        }
        let ch = cleared_leftovers(&plan, &|x, y, z| m.get(&(x, y, z)).copied().unwrap_or(AIR));
        assert_eq!(ch[0], (plan.core.0, plan.core.1, plan.core.2, block(chest::BLOCK, 2)));
        for n in &plan.nodes {
            assert!(ch.contains(&(n.0, n.1, n.2, AIR)));
        }
        if let Some(c) = plan.stripes.first() {
            assert!(ch.contains(&(c.0, c.1, c.2, gen::PLATE)));
        }
        if let Some(c) = plan.glass.first() {
            assert!(ch.contains(&(c.0, c.1, c.2, gen::GLASS)));
        }
        // ядра нет (тайник уже стоит или воздух) — ничего не трогать
        m.insert(plan.core, block(chest::BLOCK, 2));
        assert!(cleared_leftovers(&plan, &|x, y, z| m.get(&(x, y, z)).copied().unwrap_or(AIR)).is_empty());
    }

    /// Узел не ломается быстрее клиента: без начала копания или раньше интервала — отказ.
    #[test]
    fn node_needs_dig_time() {
        let iron = Some((257i16, 1u8, 0i16, 0u64));
        let gap = min_hit_interval(iron, 1);
        assert!(node_too_fast(None, gap));
        assert!(node_too_fast(Some(Duration::from_millis(300)), gap));
        assert!(!node_too_fast(Some(gap + Duration::from_millis(50)), gap));
    }

    #[test]
    fn loot_tables_by_class() {
        let reg = crate::items::get();
        let emb = crate::items::EMBEDDED.iter().find(|(k, _)| *k == "ruin_loot.json").map(|(_, v)| *v);
        let t = crate::ruins::parse(emb, None, &reg);
        assert!(t.errors.is_empty(), "{:?}", t.errors);
        let ai: Vec<i16> = ["nanochip", "ai_core", "laser_emitter"].iter().map(|k| reg.by_key(k).unwrap().id).collect();
        let (mut tools, mut rar) = (Vec::new(), Vec::new());
        for c in 1..=4 {
            let key = format!("tower:{c}");
            let (mut n_tool, mut sum_r, mut n_items, mut has_ai) = (0u32, 0u32, 0u32, false);
            for seed in 0..3000u64 {
                let v = crate::ruins::expand_with(&t, &reg, &key, seed);
                assert!(!v.is_empty(), "{key}: пусто");
                for it in v {
                    n_items += 1;
                    if reg.def(it.0).is_some_and(|d| d.tool.is_some()) {
                        n_tool += 1;
                        sum_r += crate::items::unpack(it.3).map_or(0, |(q, _)| q as u32);
                    }
                    has_ai |= ai.contains(&it.0);
                }
            }
            assert!(n_items > 0);
            if c <= 2 {
                assert!(!has_ai, "{key}: ИИ-детали в ранней башне");
            } else {
                assert!(has_ai, "{key}: нет ИИ-деталей");
            }
            tools.push(n_tool);
            rar.push(sum_r as f64 / n_tool.max(1) as f64);
        }
        assert!(tools.windows(2).all(|w| w[1] > w[0]), "шанс инструмента растёт: {tools:?}");
        assert!(rar[3] > rar[0], "редкость растёт: {rar:?}");
    }
}
