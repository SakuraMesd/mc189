//! Мини-режим «Хамелеон» (docs/CHAMELEON-MODE.md), этап 0: лобби, роли, фазы раунда, ловля, итог.
//! Раскраски пока нет (этап 2), охотник ловит «сетью» — огненным стержнем ПКМ в упор (автоматы — этап 3).
//!
//! Режим включается файлом module/chameleon/config.json с "enabled": true — он лежит только на сервере «Хамелеон»;
//! на других серверах модуль загружен, но молчит. Настройка — командами /cham (право chameleon.admin).
use mc189_module_api::*;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

mod paint;
mod village;

const DIR: &str = "module/chameleon";
const FILE: &str = "module/chameleon/config.json";
const ADMIN: &str = "chameleon.admin";
/// автомат охотника (модуль tacz189) и патроны к нему
const GUN: i16 = 5200;
const AMMO: i16 = 5201;
const MAGAZINE: i16 = 30;
/// сколько тиков автомата нет после осечки
const JAM: u64 = 120;
/// здоровье охотнику за попадание: 2 сердца
const HIT_HEAL: u32 = 4;
const HOTBAR: i32 = 36;
const AMMO_SLOT: i32 = 9;

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(default)]
pub struct Cfg {
    pub enabled: bool,
    /// где ждут раунда
    pub lobby: Option<[f64; 3]>,
    /// закрытая комната охотников на время подготовки
    pub hunters_room: Option<[f64; 3]>,
    /// центр арены: сюда выходят охотники и зрители
    pub center: Option<[f64; 3]>,
    /// точки появления прячущихся (по кругу)
    pub spawns: Vec<[f64; 3]>,
    pub min_players: usize,
    pub max_players: usize,
    /// секунды
    pub lobby_wait: u32,
    pub prep: u32,
    pub hunt: u32,
    pub end: u32,
    /// один охотник на столько прячущихся
    pub hunters_per: usize,
    pub caught_becomes_hunter: bool,
    /// сколько попаданий — пойман; сколько здоровья охотник теряет за пулю в блок (0 — ничего)
    pub hits: u32,
    pub miss: u32,
    /// рост прячущегося в процентах от обычного (35 — 0,63 блока)
    pub scale_pct: u32,
}

impl Default for Cfg {
    fn default() -> Self {
        Cfg {
            enabled: false,
            lobby: None,
            hunters_room: None,
            center: None,
            spawns: Vec::new(),
            min_players: 3,
            max_players: 16,
            lobby_wait: 30,
            prep: 60,
            hunt: 240,
            end: 10,
            hunters_per: 4,
            caught_becomes_hunter: false,
            hits: 3,
            miss: 2,
            scale_pct: 35,
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Role {
    Hider,
    Hunter,
    /// пойман (наблюдает)
    Caught,
    /// зашёл посреди раунда
    Watcher,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Phase {
    /// None — игроков мало; Some(n) — старт через n с
    Waiting(Option<u32>),
    Prep(u32),
    Hunt(u32),
    End(u32),
}

/// Что сделать на сервере (логика отдельно от сервера — её проверяют тесты).
#[derive(Clone, Debug, PartialEq)]
pub enum Act {
    All(String),
    To(i32, String),
    Bar(i32, String),
    Tp(i32, [f64; 3]),
    Gm(i32, u8),
    Clear(i32),
    Heal(i32),
    /// вернуть часть здоровья (2 — сердце)
    HealBy(i32, u32),
    /// выдать автомат и патроны
    Arm(i32),
    Log(String),
    /// белый скин прячущегося (true) или вернуть свой (false)
    Skin(i32, bool),
    /// ник над головой виден
    Tag(i32, bool),
    /// окно раскраски у прячущегося: открыть на столько секунд (true) или закрыть (false)
    Paint(i32, bool, u32),
    /// рост игрока (1 — обычный) — всем
    Scale(i32, f32),
    /// рост игрока (кого, сколько) — одному зрителю
    ScaleTo(i32, i32, f32),
    /// рост по нику — всем (игрок уже вышел, id не годится)
    ScaleName(String, f32),
}

impl Cfg {
    pub fn scale(&self) -> f32 {
        (self.scale_pct.clamp(10, 100) as f32) / 100.0
    }
}

pub struct Game {
    pub phase: Phase,
    pub roles: HashMap<i32, Role>,
    pub names: HashMap<i32, String>,
    /// ники охотников прошлого раунда: им реже выпадает снова
    pub last_hunters: HashSet<String>,
    /// кто кого поймал (для итога)
    pub catches: HashMap<i32, u32>,
    /// погибшие, ждём возрождения (ядро возрождает в хабе — вернём на арену)
    pub dead: HashSet<i32>,
    seed: u64,
}

fn mmss(s: u32) -> String {
    format!("{}:{:02}", s / 60, s % 60)
}

impl Game {
    pub fn new(seed: u64) -> Game {
        Game { phase: Phase::Waiting(None), roles: HashMap::new(), names: HashMap::new(), last_hunters: HashSet::new(), catches: HashMap::new(), dead: HashSet::new(), seed: seed | 1 }
    }

    pub fn rnd(&mut self) -> u64 {
        // xorshift64
        let mut x = self.seed;
        x ^= x << 13;
        x ^= x >> 7;
        x ^= x << 17;
        self.seed = x;
        x
    }

    pub fn count(&self, r: Role) -> usize {
        self.roles.values().filter(|v| **v == r).count()
    }

    pub fn running(&self) -> bool {
        matches!(self.phase, Phase::Prep(_) | Phase::Hunt(_))
    }

    fn name(&self, p: i32) -> String {
        self.names.get(&p).cloned().unwrap_or_else(|| format!("#{p}"))
    }

    /// Сколько охотников на n игроков: один на каждые per прячущихся, хотя бы один.
    pub fn hunters_for(n: usize, per: usize) -> usize {
        (n / (per.max(1) + 1)).max(1).min(n.saturating_sub(1)).max(1)
    }

    fn to_lobby(cfg: &Cfg, p: i32, a: &mut Vec<Act>) {
        if let Some(l) = cfg.lobby {
            a.push(Act::Tp(p, l));
        }
        a.push(Act::Gm(p, 2));
        a.push(Act::Clear(p));
        a.push(Act::Heal(p));
    }

    /// Вернуть всем участникам свои скины и ники (конец раунда, остановка).
    fn restore_all(&self, a: &mut Vec<Act>) {
        let mut ps: Vec<i32> = self.roles.keys().copied().collect();
        ps.sort();
        for p in ps {
            a.push(Act::Skin(p, false));
            a.push(Act::Tag(p, true));
            a.push(Act::Scale(p, 1.0));
            a.push(Act::Paint(p, false, 0));
        }
    }

    /// Можно ли сейчас красить: прячущийся, весь раунд.
    pub fn can_paint(&self, p: i32) -> bool {
        self.running() && self.roles.get(&p) == Some(&Role::Hider)
    }

    pub fn join(&mut self, cfg: &Cfg, p: i32, name: &str) -> Vec<Act> {
        self.names.insert(p, name.to_string());
        let mut a = Vec::new();
        if self.roles.contains_key(&p) {
            return a; // уже в игре (повторное включение режима) — роль не трогаем
        }
        if self.running() {
            // прячущиеся у него тоже маленькие
            for (&h, r) in &self.roles {
                if *r == Role::Hider {
                    a.push(Act::ScaleTo(p, h, cfg.scale()));
                }
            }
            self.roles.insert(p, Role::Watcher);
            a.push(Act::Gm(p, 3));
            if let Some(c) = cfg.center {
                a.push(Act::Tp(p, c));
            }
            a.push(Act::To(p, "§eИдёт раунд «Хамелеона» — посмотри, следующий начнётся сам.".into()));
        } else {
            Self::to_lobby(cfg, p, &mut a);
            a.push(Act::To(p, "§aДобро пожаловать в «Хамелеон»! §7Прячущиеся раскрашивают себя под арену, охотники их ищут.".into()));
        }
        a
    }

    pub fn quit(&mut self, cfg: &Cfg, p: i32) -> Vec<Act> {
        let was = self.roles.remove(&p);
        let name = self.names.remove(&p);
        let mut a = Vec::new();
        // ушёл маленьким — у остальных он снова обычный (если вернётся, будет своего роста)
        if was == Some(Role::Hider) {
            if let Some(n) = name {
                a.push(Act::ScaleName(n, 1.0));
            }
        }
        self.catches.remove(&p);
        self.dead.remove(&p);
        if self.running() && matches!(was, Some(Role::Hider | Role::Hunter)) {
            a.extend(self.check_end(cfg));
        }
        a
    }

    /// Раунд кончился сам (не осталось одной из сторон)?
    fn check_end(&mut self, cfg: &Cfg) -> Vec<Act> {
        if !self.running() {
            return Vec::new();
        }
        if self.count(Role::Hider) == 0 {
            return self.finish(cfg, true);
        }
        if self.count(Role::Hunter) == 0 {
            return self.finish(cfg, false);
        }
        Vec::new()
    }

    pub fn start(&mut self, cfg: &Cfg, online: &[i32]) -> Vec<Act> {
        let mut a = Vec::new();
        if online.len() < 2 {
            a.push(Act::All("§cДля раунда нужно хотя бы 2 игрока".into()));
            return a;
        }
        let mut ps: Vec<i32> = online.to_vec();
        ps.sort();
        // перемешать, потом бывшие охотники — в конец списка кандидатов
        for i in (1..ps.len()).rev() {
            let j = (self.rnd() % (i as u64 + 1)) as usize;
            ps.swap(i, j);
        }
        let watchers: Vec<i32> = ps.split_off(ps.len().min(cfg.max_players.max(2)));
        // прошлый раунд мог не дойти до лобби (старт во время итога): сначала всем своё
        self.restore_all(&mut a);
        let mut cand = ps.clone();
        cand.sort_by_key(|p| self.last_hunters.contains(&self.name(*p)));
        let h = Self::hunters_for(ps.len(), cfg.hunters_per);
        let hunters: HashSet<i32> = cand.into_iter().take(h).collect();
        self.roles.clear();
        self.catches.clear();
        self.dead.clear();
        let mut k = 0;
        for &p in &ps {
            let hunter = hunters.contains(&p);
            self.roles.insert(p, if hunter { Role::Hunter } else { Role::Hider });
            a.push(Act::Clear(p));
            a.push(Act::Heal(p));
            a.push(Act::Gm(p, 2));
            if hunter {
                if let Some(r) = cfg.hunters_room.or(cfg.lobby) {
                    a.push(Act::Tp(p, r));
                }
                a.push(Act::To(p, format!("§c§lТы — охотник. §fЖди {} с, пока прячущиеся маскируются.", cfg.prep)));
            } else {
                let spot = if cfg.spawns.is_empty() { cfg.center } else { Some(cfg.spawns[k % cfg.spawns.len()]) };
                k += 1;
                if let Some(s) = spot {
                    a.push(Act::Tp(p, s));
                }
                a.push(Act::Skin(p, true));
                a.push(Act::Tag(p, false));
                a.push(Act::Scale(p, cfg.scale()));
                a.push(Act::Paint(p, true, cfg.prep + cfg.hunt));
                a.push(Act::To(p, format!("§a§lТы прячешься. §fТы маленький и белый, ника над тобой не видно. У тебя {} с: найди место и раскрась себя под него — §eZ§f открывает раскраску (красить можно весь раунд).", cfg.prep)));
            }
        }
        for &p in &watchers {
            self.roles.insert(p, Role::Watcher);
            a.push(Act::Gm(p, 3));
            a.push(Act::To(p, "§7Мест в раунде нет — смотришь со стороны.".into()));
        }
        let hn: Vec<String> = ps.iter().filter(|p| hunters.contains(p)).map(|p| self.name(*p)).collect();
        a.push(Act::All(format!("§6Раунд начался! §fОхотники: §c{}§f, прячущихся: §a{}", hn.join(", "), ps.len() - hn.len())));
        a.push(Act::Log(format!("раунд: игроков {}, охотники {}", ps.len(), hn.join(","))));
        self.phase = Phase::Prep(cfg.prep);
        a
    }

    fn begin_hunt(&mut self, cfg: &Cfg) -> Vec<Act> {
        let mut a = Vec::new();
        self.phase = Phase::Hunt(cfg.hunt);
        let hunters: Vec<i32> = self.roles.iter().filter(|(_, r)| **r == Role::Hunter).map(|(p, _)| *p).collect();
        for p in hunters {
            if let Some(c) = cfg.center.or_else(|| cfg.spawns.first().copied()) {
                a.push(Act::Tp(p, c));
            }
            a.push(Act::Arm(p));
            a.push(Act::To(p, "§cОхота! §fЛКМ — огонь, ПКМ — прицел, R — перезарядка. Мимо, в блок, — теряешь здоровье, попал — +2 сердца.".into()));
        }
        a.push(Act::All(format!("§c§lОхота началась! §fУ охотников {}.", mmss(cfg.hunt))));
        a
    }

    pub fn finish(&mut self, cfg: &Cfg, hunters_won: bool) -> Vec<Act> {
        let mut a = Vec::new();
        for (&p, r) in &self.roles {
            if *r == Role::Hider {
                a.push(Act::Paint(p, false, 0));
            }
        }
        let alive: Vec<String> = self.roles.iter().filter(|(_, r)| **r == Role::Hider).map(|(p, _)| self.name(*p)).collect();
        if hunters_won {
            a.push(Act::All("§c§lОхотники победили! §fВсе прячущиеся пойманы.".into()));
        } else {
            a.push(Act::All(format!("§a§lПрячущиеся победили! §fДожили: §a{}", alive.join(", "))));
        }
        if let Some((p, n)) = self.catches.iter().max_by_key(|(p, n)| (**n, -**p)) {
            a.push(Act::All(format!("§7Лучший охотник: §f{} §7(поймано {n})", self.name(*p))));
        }
        a.push(Act::Log(format!("итог: {}", if hunters_won { "охотники" } else { "прячущиеся" })));
        self.last_hunters = self.roles.iter().filter(|(p, r)| **r == Role::Hunter || self.catches.contains_key(p)).map(|(p, _)| self.name(*p)).collect();
        self.phase = Phase::End(cfg.end);
        let _ = cfg;
        a
    }

    /// Прячущегося поймали (by — охотник; None — погиб сам).
    pub fn caught(&mut self, cfg: &Cfg, p: i32, by: Option<i32>) -> Vec<Act> {
        let mut a = Vec::new();
        if !matches!(self.phase, Phase::Hunt(_)) || self.roles.get(&p) != Some(&Role::Hider) {
            return a;
        }
        let who = self.name(p);
        a.push(Act::Skin(p, false));
        a.push(Act::Tag(p, true));
        a.push(Act::Scale(p, 1.0));
        a.push(Act::Paint(p, false, 0));
        match by {
            Some(h) => {
                *self.catches.entry(h).or_default() += 1;
                a.push(Act::All(format!("§e{who} §fпойман — его нашёл §c{}", self.name(h))));
            }
            None => a.push(Act::All(format!("§e{who} §fвыбыл")))
        }
        if cfg.caught_becomes_hunter {
            self.roles.insert(p, Role::Hunter);
            a.push(Act::Gm(p, 2));
            a.push(Act::Heal(p));
            a.push(Act::Arm(p));
            a.push(Act::To(p, "§cТеперь ты охотник!".into()));
        } else {
            self.roles.insert(p, Role::Caught);
            a.push(Act::Gm(p, 3));
            a.push(Act::To(p, "§7Тебя поймали — смотри, как прячутся остальные.".into()));
        }
        a.extend(self.check_end(cfg));
        a
    }

    /// Раз в секунду.
    pub fn second(&mut self, cfg: &Cfg, online: &[i32]) -> Vec<Act> {
        let mut a = Vec::new();
        match self.phase {
            Phase::Waiting(left) => {
                let n = online.len();
                if n < cfg.min_players.max(2) {
                    if left.is_some() {
                        a.push(Act::All("§cСтарт отменён: игроков меньше нужного".into()));
                    }
                    self.phase = Phase::Waiting(None);
                    for &p in online {
                        a.push(Act::Bar(p, format!("§fЖдём игроков: §e{n}/{}", cfg.min_players.max(2))));
                    }
                } else {
                    let l = left.unwrap_or(cfg.lobby_wait);
                    if left.is_none() {
                        a.push(Act::All(format!("§aИгроков хватает — раунд через {l} с")));
                    }
                    if l == 0 {
                        a.extend(self.start(cfg, online));
                    } else {
                        for &p in online {
                            a.push(Act::Bar(p, format!("§fСтарт через §e{l} с §7(игроков {n})")));
                        }
                        self.phase = Phase::Waiting(Some(l - 1));
                    }
                }
            }
            Phase::Prep(l) => {
                if l == 0 {
                    a.extend(self.begin_hunt(cfg));
                } else {
                    for (&p, r) in &self.roles {
                        let t = match r {
                            Role::Hunter => format!("§cОхота через §f{l} с"),
                            _ => format!("§aМаскируйся! §fОхотники выйдут через §e{l} с"),
                        };
                        a.push(Act::Bar(p, t));
                    }
                    self.phase = Phase::Prep(l - 1);
                }
            }
            Phase::Hunt(l) => {
                if l == 0 {
                    a.extend(self.finish(cfg, false));
                } else {
                    let left = self.count(Role::Hider);
                    for &p in self.roles.keys() {
                        a.push(Act::Bar(p, format!("§cОхота §f{} §7· прячущихся осталось §a{left}", mmss(l))));
                    }
                    self.phase = Phase::Hunt(l - 1);
                }
            }
            Phase::End(l) => {
                if l == 0 {
                    self.restore_all(&mut a);
                    for &p in online {
                        Self::to_lobby(cfg, p, &mut a);
                    }
                    self.roles.clear();
                    self.catches.clear();
                    self.phase = Phase::Waiting(None);
                } else {
                    self.phase = Phase::End(l - 1);
                }
            }
        }
        a
    }

    /// Остановить раунд без победителя (команда).
    pub fn stop(&mut self, cfg: &Cfg, online: &[i32]) -> Vec<Act> {
        let mut a = vec![Act::All("§cРаунд остановлен".into())];
        self.restore_all(&mut a);
        for &p in online {
            Self::to_lobby(cfg, p, &mut a);
        }
        self.roles.clear();
        self.catches.clear();
        self.phase = Phase::Waiting(None);
        a
    }

    /// Игрок погиб (здоровье 0): в охоту прячущийся выбывает; запомнить — после возрождения вернуть на место.
    pub fn died(&mut self, cfg: &Cfg, p: i32) -> Vec<Act> {
        if !self.running() || !self.roles.contains_key(&p) || !self.dead.insert(p) {
            return Vec::new();
        }
        self.caught(cfg, p, None)
    }

    /// Погибший возродился (ядро ставит его в хаб): вернуть туда, где ему место по роли и фазе.
    pub fn respawned(&mut self, cfg: &Cfg, p: i32) -> Vec<Act> {
        if !self.dead.remove(&p) {
            return Vec::new();
        }
        let mut a = Vec::new();
        let spot = match (self.phase, self.roles.get(&p)) {
            (Phase::Prep(_), Some(Role::Hider)) => if cfg.spawns.is_empty() { cfg.center } else { Some(cfg.spawns[(self.rnd() % cfg.spawns.len() as u64) as usize]) },
            (Phase::Prep(_), Some(Role::Hunter)) => cfg.hunters_room.or(cfg.lobby),
            (Phase::Prep(_) | Phase::Hunt(_), Some(_)) => cfg.center.or_else(|| cfg.spawns.first().copied()),
            _ => None,
        };
        if let Some(c) = spot {
            a.push(Act::Tp(p, c));
        }
        match self.roles.get(&p) {
            Some(Role::Caught | Role::Watcher) => a.push(Act::Gm(p, 3)),
            Some(Role::Hunter) if matches!(self.phase, Phase::Hunt(_)) => {
                a.push(Act::Heal(p));
                a.push(Act::Arm(p));
            }
            Some(_) => a.push(Act::Heal(p)),
            None => {}
        }
        a
    }

    pub fn status(&self) -> String {
        let ph = match self.phase {
            Phase::Waiting(None) => "ждём игроков".to_string(),
            Phase::Waiting(Some(l)) => format!("старт через {l} с"),
            Phase::Prep(l) => format!("подготовка, {l} с"),
            Phase::Hunt(l) => format!("охота, {}", mmss(l)),
            Phase::End(l) => format!("итог, {l} с"),
        };
        format!("§6Хамелеон: §f{ph} §7· охотников {} · прячущихся {} · поймано {}", self.count(Role::Hunter), self.count(Role::Hider), self.count(Role::Caught))
    }
}

// ---------- модуль ----------

struct St {
    cfg: Cfg,
    game: Game,
    ticks: u64,
    /// идёт постройка деревни (/cham village): ставится по частям в тиках
    build: Option<Build>,
    /// охота: сколько раз попали в прячущегося; пули мимо за этот тик; у кого осечка (до какого тика);
    /// здоровье охотника с учётом ещё не применённого урона (когда, сколько)
    hits: HashMap<i32, u32>,
    missed: HashMap<i32, u32>,
    jam: HashMap<i32, u64>,
    health: HashMap<i32, (u64, f32)>,
}

/// Постройка по плану: мир, начало плана в мире (x, y земли, z), где остановились.
struct Build {
    plan: village::Plan,
    world: u32,
    ox: i32,
    oy: i32,
    oz: i32,
    cursor: usize,
    changed: usize,
    by: i32,
}

/// за тик: проверить не больше стольких клеток и поставить не больше стольких блоков
const BUILD_CHECKS: usize = 40_000;
const BUILD_SETS: usize = 2_500;

struct Chameleon {
    st: Mutex<St>,
}

impl Default for Chameleon {
    fn default() -> Self {
        let seed = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(7, |d| d.as_nanos() as u64);
        Chameleon { st: Mutex::new(St { cfg: Cfg::default(), game: Game::new(seed), ticks: 0, build: None, hits: HashMap::new(), missed: HashMap::new(), jam: HashMap::new(), health: HashMap::new() }) }
    }
}

fn load() -> Result<Cfg, String> {
    match std::fs::read_to_string(FILE) {
        Ok(t) => serde_json::from_str(&t).map_err(|e| format!("{FILE}: {e}")),
        Err(_) => Ok(Cfg::default()),
    }
}

fn save(cfg: &Cfg) -> Result<(), String> {
    std::fs::create_dir_all(DIR).map_err(|e| e.to_string())?;
    let tmp = format!("{FILE}.tmp");
    std::fs::write(&tmp, serde_json::to_string_pretty(cfg).unwrap()).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, FILE).map_err(|e| e.to_string())
}

/// Холсты прячущихся: игрок → (холст RGBA, изменён — разослать, правок в эту секунду, секунда).
struct Canvas {
    rgba: Vec<u8>,
    dirty: bool,
    rate: u32,
    sec: u64,
}

fn canvases() -> &'static Mutex<HashMap<i32, Canvas>> {
    static C: std::sync::OnceLock<Mutex<HashMap<i32, Canvas>>> = std::sync::OnceLock::new();
    C.get_or_init(Default::default)
}

/// Поза (MC189|PoseC): 0..4, поворот тела, где встал точно (места в сети округлены до 1/32 блока — к стене вплотную не
/// встать), стена перед лицом (тело вровень с лицом, а не со спиной).
#[derive(Clone, Copy, Debug, PartialEq, Default)]
struct Pose {
    pose: u8,
    yaw: f32,
    at: Option<(f64, f64)>,
    front: bool,
}

/// Позы игроков (MC189|Pose): игрок → (ник, поза).
fn poses() -> &'static Mutex<HashMap<i32, (String, Pose)>> {
    static P: std::sync::OnceLock<Mutex<HashMap<i32, (String, Pose)>>> = std::sync::OnceLock::new();
    P.get_or_init(Default::default)
}

fn pose_msg(name: &str, q: &Pose) -> Vec<u8> {
    let mut j = serde_json::json!({ "name": name, "pose": q.pose, "yaw": q.yaw, "front": q.front });
    if let Some((x, z)) = q.at {
        j["x"] = x.into();
        j["z"] = z.into();
    }
    j.to_string().into_bytes()
}

/// Встать обычно (начало раунда, лобби, пойман, вышел) — у всех.
fn pose_reset(s: &Server, p: i32) {
    let Some((name, ..)) = poses().lock().unwrap().remove(&p) else { return };
    let m = pose_msg(&name, &Pose::default());
    for q in s.players() {
        s.send_plugin(q, "MC189|Pose", &m);
    }
}

/// MC189|PoseC: u8 поза, f32 поворот [, f64 x, f64 z, u8 стена спереди] — правильный ли.
fn pose_parse(d: &[u8]) -> Option<Pose> {
    let f = |i: usize| d.get(i..i + 8).and_then(|b| b.try_into().ok()).map(f64::from_be_bytes).filter(|v| v.is_finite());
    let yaw = f32::from_be_bytes(d.get(1..5)?.try_into().ok()?);
    if !(d.len() == 5 || d.len() == 22) || d[0] > 4 || !yaw.is_finite() {
        return None;
    }
    let (at, front) = if d.len() == 22 { (Some((f(5)?, f(13)?)), d[21] == 1) } else { (None, false) };
    Some(Pose { pose: d[0], yaw: yaw.rem_euclid(360.0), at, front })
}

/// Рамка прячущегося для пуль: кубики вдоль частей тела (как на экране — рост, поза, куда повёрнут), от ног.
fn hitbox(scale: f64, pose: u8, yaw: f32, front: bool) -> Vec<[f64; 6]> {
    // в пикселях модели (32 — весь рост): вправо x, вверх от y0 до y1, вперёд z, полширины
    let mut c: Vec<(f64, f64, f64, f64, f64)> = Vec::new();
    match pose {
        3 => {
            // лёжа на спине: ноги вперёд на 16, голова назад на 16; всё на полу
            for k in 0..4 {
                let z = 14.0 - k as f64 * 3.5;
                c.extend([(-2.0, 0.0, 4.0, z, 2.2), (2.0, 0.0, 4.0, z, 2.2)]);
            }
            for k in 0..4 {
                let z = 1.0 - k as f64 * 3.0;
                c.extend([(-6.0, 0.0, 4.0, z, 2.2), (-2.0, 0.0, 4.0, z, 2.2), (2.0, 0.0, 4.0, z, 2.2), (6.0, 0.0, 4.0, z, 2.2)]);
            }
            c.push((0.0, 0.0, 8.0, -12.0, 4.2));
        }
        4 => {
            // кубик 14,4 пикселя
            for x in [-4.8, 0.0, 4.8] {
                for z in [-4.8, 0.0, 4.8] {
                    c.push((x, 0.0, 14.4, z, 2.6));
                }
            }
        }
        _ => {
            // в позе туловище, руки и ноги — вровень со спиной (или с лицом, если стена спереди)
            let z = if pose == 0 { 0.0 } else if front { 2.0 } else { -2.0 };
            c.push((0.0, 24.0, 32.0, 0.0, 4.2)); // голова
            c.extend([(-2.0, 12.0, 24.0, z, 2.2), (2.0, 12.0, 24.0, z, 2.2)]); // туловище
            if pose == 2 {
                for side in [-1.0, 1.0] {
                    for t in [1.0, 4.0, 7.5] {
                        let y = 22.0 + 0.59 * t;
                        c.push((side * (5.0 + 0.81 * t), y - 2.2, y + 2.2, z, 2.2)); // руки вверх в стороны
                    }
                    for t in [2.0, 6.0, 10.0] {
                        let y = 12.0 - 0.94 * t;
                        c.push((side * (1.9 + 0.34 * t), y - 2.2, y + 2.2, z, 2.2)); // ноги врозь
                    }
                }
            } else {
                c.extend([(-2.0, 0.0, 12.0, z, 2.2), (2.0, 0.0, 12.0, z, 2.2), (-6.0, 12.0, 24.0, z, 2.2), (6.0, 12.0, 24.0, z, 2.2)]);
            }
        }
    }
    let u = 0.0586 * scale;
    let (sn, cs) = (yaw as f64).to_radians().sin_cos();
    c.iter()
        .map(|&(x, y0, y1, z, h)| {
            // вправо у игрока — (−cos, −sin), вперёд — (−sin, cos)
            let (wx, wz) = (-cs * x - sn * z, -sn * x + cs * z);
            [(wx - h) * u, y0 * u, (wz - h) * u, (wx + h) * u, y1 * u, (wz + h) * u]
        })
        .collect()
}

fn base() -> &'static Vec<u8> {
    static B: std::sync::OnceLock<Vec<u8>> = std::sync::OnceLock::new();
    B.get_or_init(paint::white)
}

/// правок раскраски в секунду с одного игрока (больше — отбрасываются)
const PAINT_RATE: u32 = 24; // клиент шлёт не чаще 8 раз в секунду — запас втрое

/// Правила мини-игры у клиента (MC189|Arena): без теней и пыли, один свет, без ресурс-паков и шейдеров.
fn arena(s: &Server, p: Player, on: bool) {
    s.send_plugin(p, "MC189|Arena", &[on as u8]);
}

/// Вечный ясный полдень и никакого урона от падений, пока режим включён.
fn always_day(s: &Server, on: bool) {
    if on {
        s.run_command(None, "weather clear");
        s.run_command(None, "time freeze noon");
        s.run_command(None, "falldamage off");
    } else {
        s.run_command(None, "time run");
        s.run_command(None, "falldamage on");
    }
}

fn scale_msg(name: &str, v: f32) -> Vec<u8> {
    serde_json::json!({ "name": name, "scale": v }).to_string().into_bytes()
}

fn run(s: &Server, acts: Vec<Act>) {
    for a in acts {
        match a {
            Act::All(t) => s.broadcast(&t),
            Act::To(p, t) => {
                s.send_message(p, &t);
            }
            Act::Bar(p, t) => {
                s.action_bar(p, &t);
            }
            Act::Log(t) => s.log(&t),
            Act::Tp(p, c) => {
                if let Some(n) = s.player_name(p) {
                    s.run_command(None, &format!("tp {n} {:.2} {:.2} {:.2}", c[0], c[1], c[2]));
                }
            }
            Act::Gm(p, g) => {
                if g == 3 {
                    pose_reset(s, p);
                }
                if let Some(n) = s.player_name(p) {
                    s.run_command(None, &format!("gm {g} {n}"));
                }
            }
            Act::Clear(p) => {
                pose_reset(s, p); // начало раунда и лобби
                if let Some(n) = s.player_name(p) {
                    s.run_command(None, &format!("clear {n}"));
                }
            }
            Act::HealBy(p, n) => {
                if let Some(name) = s.player_name(p) {
                    s.run_command(None, &format!("heal {name} {n}"));
                }
            }
            Act::Heal(p) => {
                if let Some(n) = s.player_name(p) {
                    s.run_command(None, &format!("heal {n}"));
                }
            }
            Act::Arm(p) => {
                s.set_slot(p, HOTBAR, None, Item::new(GUN, 1, MAGAZINE));
                s.set_slot(p, AMMO_SLOT, None, Item::new(AMMO, 64, 0));
            }
            Act::Skin(p, white) => {
                if white {
                    let rgba = base().clone();
                    s.set_skin(p, &paint::png(&rgba), false);
                    canvases().lock().unwrap().insert(p, Canvas { rgba, dirty: false, rate: 0, sec: 0 });
                } else {
                    canvases().lock().unwrap().remove(&p);
                    s.reset_skin(p);
                }
            }
            Act::Paint(p, open, secs) => {
                let j = if open { serde_json::json!({ "op": "open", "secs": secs }) } else { serde_json::json!({ "op": "close" }) };
                s.send_plugin(p, "MC189|Paint", j.to_string().as_bytes());
            }
            Act::Scale(p, v) => {
                if v >= 1.0 {
                    s.set_hitbox(p, &[]);
                }
                if let Some(n) = s.player_name(p) {
                    let m = scale_msg(&n, v);
                    for q in s.players() {
                        s.send_plugin(q, "MC189|Scale", &m);
                    }
                }
            }
            Act::ScaleName(n, v) => {
                let m = scale_msg(&n, v);
                for q in s.players() {
                    s.send_plugin(q, "MC189|Scale", &m);
                }
            }
            Act::ScaleTo(to, p, v) => {
                if let Some(n) = s.player_name(p) {
                    s.send_plugin(to, "MC189|Scale", &scale_msg(&n, v));
                }
            }
            Act::Tag(p, visible) => {
                s.set_nametag(p, visible);
            }
        }
    }
}

/// Блоки арены (id << 4 | мета): разные по цвету пятна, под которые можно маскироваться.
const PATCHES: [u32; 16] = [
    2 << 4,         // трава
    12 << 4,        // песок
    45 << 4,        // кирпич
    98 << 4,        // каменный кирпич
    5 << 4,         // дуб
    5 << 4 | 1,     // ель
    35 << 4,        // белая шерсть
    35 << 4 | 1,    // оранжевая
    35 << 4 | 5,    // лаймовая
    35 << 4 | 11,   // синяя
    35 << 4 | 14,   // красная
    35 << 4 | 15,   // чёрная
    13 << 4,        // гравий
    170 << 4,       // сено
    4 << 4,         // булыжник
    172 << 4,       // обожжённая глина
];

/// Заготовка арены 48×48 от точки (x, y — пол, z): пол пятнами, стены, укрытия; комната охотников над ареной.
const ARENA: i32 = 48;

fn build_arena(s: &Server, g: &mut Game, cfg: &mut Cfg, w: u32, x0: i32, y0: i32, z0: i32) -> usize {
    const N: i32 = ARENA;
    let mut n = 0;
    let mut put = |x: i32, y: i32, z: i32, b: u32| {
        if s.get_block(w, x, y, z) != b && s.set_block(w, x, y, z, b) {
            n += 1;
        }
    };
    let pick: Vec<u32> = (0..36).map(|_| PATCHES[(g.rnd() % PATCHES.len() as u64) as usize]).collect();
    for dx in 0..N {
        for dz in 0..N {
            let b = pick[((dx / 8) * 6 + dz / 8) as usize];
            put(x0 + dx, y0, z0 + dz, b);
            let edge = dx == 0 || dz == 0 || dx == N - 1 || dz == N - 1;
            for dy in 1..=6 {
                put(x0 + dx, y0 + dy, z0 + dz, if edge && dy <= 5 { 98 << 4 } else { 0 });
            }
        }
    }
    // укрытия: стенки и столбы из тех же материалов
    for _ in 0..14 {
        let (cx, cz) = (4 + (g.rnd() % (N as u64 - 10)) as i32, 4 + (g.rnd() % (N as u64 - 10)) as i32);
        let b = PATCHES[(g.rnd() % PATCHES.len() as u64) as usize];
        let (lx, lz) = if g.rnd() % 2 == 0 { (4, 1) } else { (1, 4) };
        let h = 2 + (g.rnd() % 2) as i32;
        // не на точках, куда ставят игроков (центр и точки прячущихся) — иначе игрок окажется внутри блока
        let spots = [(N / 2, N / 2), (6, 6), (N - 7, 6), (6, N - 7), (N - 7, N - 7), (N / 2, 6), (N / 2, N - 7), (6, N / 2), (N - 7, N / 2)];
        if spots.iter().any(|&(sx, sz)| (cx..cx + lx).contains(&sx) && (cz..cz + lz).contains(&sz)) {
            continue;
        }
        for dx in 0..lx {
            for dz in 0..lz {
                for dy in 1..=h {
                    put(x0 + cx + dx, y0 + dy, z0 + cz + dz, b);
                }
            }
        }
    }
    // комната охотников: замкнутая коробка 3×3×3 внутри, высоко над ареной
    let (rx, ry, rz) = (x0 + N / 2, y0 + 24, z0 + N / 2);
    for dx in -2i32..=2 {
        for dz in -2i32..=2 {
            for dy in -1..=3 {
                let inside = dx.abs() <= 1 && dz.abs() <= 1 && (0..=2).contains(&dy);
                put(rx + dx, ry + dy, rz + dz, if inside { 0 } else { 98 << 4 });
            }
        }
    }
    let c = |dx: i32, dz: i32| [(x0 + dx) as f64 + 0.5, (y0 + 1) as f64, (z0 + dz) as f64 + 0.5];
    cfg.center = Some(c(N / 2, N / 2));
    cfg.hunters_room = Some([rx as f64 + 0.5, ry as f64, rz as f64 + 0.5]);
    cfg.spawns = [(6, 6), (N - 7, 6), (6, N - 7), (N - 7, N - 7), (N / 2, 6), (N / 2, N - 7), (6, N / 2), (N - 7, N / 2)].iter().map(|&(a, b)| c(a, b)).collect();
    n
}

impl Chameleon {
    fn online(s: &Server) -> Vec<i32> {
        s.players()
    }
}

impl Module for Chameleon {
    fn enable(&self, s: &Server) {
        s.register_command("cham", "мини-режим «Хамелеон»: /cham — состояние");
        let mut st = self.st.lock().unwrap();
        match load() {
            Ok(c) => st.cfg = c,
            Err(e) => s.log(&format!("настройки не приняты: {e}")),
        }
        if st.cfg.enabled {
            s.log("режим «Хамелеон» включён");
            always_day(s, true);
            s.claim_hits(true);
            for p in s.players() {
                let name = s.player_name(p).unwrap_or_default();
                let cfg = st.cfg.clone();
                let acts = st.game.join(&cfg, p, &name);
                arena(s, p, true);
                run(s, acts);
            }
        }
    }

    /// Выгрузка или перезагрузка модуля посреди раунда: вернуть скины и ники, раунд остановить.
    fn disable(&self, s: &Server) {
        let mut st = self.st.lock().unwrap();
        let mut a = Vec::new();
        st.game.restore_all(&mut a);
        st.game.roles.clear();
        drop(st);
        run(s, a);
    }

    fn join(&self, s: &Server, p: Player) {
        let mut st = self.st.lock().unwrap();
        if !st.cfg.enabled {
            return;
        }
        let name = s.player_name(p).unwrap_or_default();
        let cfg = st.cfg.clone();
        let acts = st.game.join(&cfg, p, &name);
        drop(st);
        arena(s, p, true);
        for (name, q) in poses().lock().unwrap().values() {
            s.send_plugin(p, "MC189|Pose", &pose_msg(name, q)); // кто в какой позе
        }
        run(s, acts);
    }

    fn quit(&self, s: &Server, p: Player) {
        canvases().lock().unwrap().remove(&p);
        pose_reset(s, p);
        let mut st = self.st.lock().unwrap();
        if !st.cfg.enabled {
            return;
        }
        let cfg = st.cfg.clone();
        let acts = st.game.quit(&cfg, p);
        drop(st);
        run(s, acts);
    }

    fn tick(&self, s: &Server) {
        let mut st = self.st.lock().unwrap();
        if st.build.is_some() {
            let done = Self::build_step(s, &mut st);
            if let Some(msg) = done {
                let by = st.build.take().map_or(-1, |b| b.by);
                let saved = save(&st.cfg).err();
                drop(st);
                s.log(&msg);
                if by >= 0 {
                    s.send_message(by, &msg);
                }
                if let Some(e) = saved {
                    s.log(&format!("настройки не сохранились: {e}"));
                }
                return;
            }
        }
        if !st.cfg.enabled {
            return;
        }
        st.ticks += 1;
        let cfg = st.cfg.clone();
        let mut acts = Vec::new();
        // погиб (упал, оружие охотника на этапе 3): прячущийся в охоту выбывает; после возрождения (ядро ставит в хаб)
        // — обратно на арену по роли
        if st.game.running() {
            let ps: Vec<i32> = st.game.roles.keys().copied().collect();
            for p in ps {
                match s.player_info(p) {
                    Some(i) if i.health <= 0.0 => acts.extend(st.game.died(&cfg, p)),
                    Some(_) if st.game.dead.contains(&p) => acts.extend(st.game.respawned(&cfg, p)),
                    _ => {}
                }
            }
        }
        acts.extend(Self::hunt_tick(s, &mut st, &cfg));
        // раскраска: изменённые холсты — всем, не чаще 4 раз в секунду
        if st.ticks % 5 == 0 {
            let mut out = Vec::new();
            for (&p, c) in canvases().lock().unwrap().iter_mut() {
                if c.dirty {
                    c.dirty = false;
                    out.push((p, paint::png(&c.rgba)));
                }
            }
            for (p, png) in out {
                s.set_skin(p, &png, false);
            }
        }
        if st.ticks % 20 == 0 {
            let online = Self::online(s);
            acts.extend(st.game.second(&cfg, &online));
        }
        drop(st);
        run(s, acts);
    }

    /// MC189|PaintC от прячущегося: 1 — пиксели (u16 n, n × (u16 пиксель, r, g, b)), 2 — снова белый.
    fn plugin_message(&self, s: &Server, p: Player, channel: &str, data: &[u8]) -> bool {
        if channel == "MC189|PoseC" {
            // поза: всем, кто играет (наблюдателям не нужна)
            if !self.st.lock().unwrap().cfg.enabled || s.player_info(p).is_none_or(|i| i.gamemode == 3) {
                return true;
            }
            let (Some(mut pose), Some(name)) = (pose_parse(data), s.player_name(p)) else { return true };
            // точное место — только рядом с тем, где игрок на самом деле
            pose.at = pose.at.filter(|(x, z)| s.player_pos(p).is_some_and(|o| (o.x - x).hypot(o.z - z) < 1.0));
            if pose.pose == 0 {
                pose_reset(s, p);
                return true;
            }
            let same = poses().lock().unwrap().insert(p, (name.clone(), pose)).is_some_and(|o| o.1 == pose);
            if !same {
                let m = pose_msg(&name, &pose);
                for q in s.players() {
                    s.send_plugin(q, "MC189|Pose", &m);
                }
            }
            return true;
        }
        if channel != "MC189|PaintC" {
            return false;
        }
        let ok = {
            let st = self.st.lock().unwrap();
            st.cfg.enabled && st.game.can_paint(p)
        };
        if !ok || data.is_empty() {
            return true;
        }
        let now = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_secs());
        let mut cs = canvases().lock().unwrap();
        let Some(c) = cs.get_mut(&p) else { return true };
        if c.sec != now {
            c.sec = now;
            c.rate = 0;
        }
        c.rate += 1;
        if c.rate > PAINT_RATE {
            return true;
        }
        match data[0] {
            1 => match paint::apply(&mut c.rgba, base(), &data[1..]) {
                Some(n) if n > 0 => c.dirty = true,
                Some(_) => {}
                None => s.log(&format!("раскраска: плохой пакет от {p} ({} байт)", data.len())),
            },
            2 => {
                c.rgba = base().clone();
                c.dirty = true;
            }
            _ => {}
        }
        true
    }

    /// Автомат в раунде не выбросить.
    fn use_item(&self, _s: &Server, p: Player, kind: u32, _slot: i32, item: Item) -> bool {
        if kind != use_kind::DROP || (item.id != GUN && item.id != AMMO) {
            return false;
        }
        let st = self.st.lock().unwrap();
        st.cfg.enabled && st.game.roles.get(&p) == Some(&Role::Hunter)
    }

    /// Пуля: в прячущегося — ранен или пойман, в блок — промах (разбирает тик).
    fn bullet_hit(&self, s: &Server, shooter: Player, hit: &Hit) {
        let mut st = self.st.lock().unwrap();
        if !st.cfg.enabled || !matches!(st.game.phase, Phase::Hunt(_)) || st.game.roles.get(&shooter) != Some(&Role::Hunter) {
            return;
        }
        if hit.kind == Hit::BLOCK {
            *st.missed.entry(shooter).or_default() += 1;
            return;
        }
        if hit.kind != Hit::PLAYER || st.game.roles.get(&hit.player) != Some(&Role::Hider) {
            return;
        }
        let n = st.hits.entry(hit.player).or_default();
        *n += 1;
        let (n, need) = (*n, st.cfg.hits.max(1));
        if let Some((_, h)) = st.health.get_mut(&shooter) {
            *h += HIT_HEAL as f32;
        }
        let mut acts = Vec::new();
        if n >= need {
            let cfg = st.cfg.clone();
            acts = st.game.caught(&cfg, hit.player, Some(shooter));
        } else {
            acts.push(Act::Bar(hit.player, format!("§cВ тебя попали! §f{n}/{need}")));
            acts.push(Act::Bar(shooter, format!("§aПопал! §f{n}/{need}")));
        }
        acts.push(Act::HealBy(shooter, HIT_HEAL));
        drop(st);
        if n < need {
            // видно и слышно, что ранен; не до смерти — поимку считает счёт попаданий
            if s.player_info(hit.player).is_some_and(|i| i.health > 8.0) {
                s.damage_player(hit.player, 2.0, "ранен");
            }
        }
        run(s, acts);
    }

    fn block_break(&self, s: &Server, p: Player, _w: u32, _x: i32, _y: i32, _z: i32, _old: u32) -> bool {
        self.locked(s, p)
    }

    fn block_place(&self, s: &Server, p: Player, w: u32, x: i32, y: i32, z: i32, b: u32) -> bool {
        // двери, люки, калитки, кнопки — тот же блок с другим состоянием: можно
        if b >> 4 != 0 && s.get_block(w, x, y, z) >> 4 == b >> 4 {
            return false;
        }
        self.locked(s, p)
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "cham" {
            return false;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        let mut st = self.st.lock().unwrap();
        let admin = p < 0 || s.has_perm(p, ADMIN); // p < 0 — консоль
        let sub = a.first().copied().unwrap_or("");
        if sub.is_empty() || !admin {
            let msg = if !st.cfg.enabled { "§7«Хамелеон» на этом сервере выключен".to_string() } else { st.game.status() };
            drop(st);
            s.send_message(p, &msg);
            if !sub.is_empty() && !admin {
                s.send_message(p, "§cНастраивать режим может только администратор");
            }
            return true;
        }
        let pos = s.player_pos(p);
        let here = pos.map(|q| [q.x, q.y, q.z]);
        let mut acts: Vec<Act> = Vec::new();
        let mut changed = false;
        let reply: String = match sub {
            "on" if st.cfg.enabled => "§7Режим уже включён".into(),
            "off" if !st.cfg.enabled => "§7Режим уже выключен".into(),
            "on" | "off" => {
                if sub == "on" {
                    // правка config.json на диске при выключенном режиме не теряется
                    if let Ok(c) = load() {
                        st.cfg = c;
                    }
                }
                st.cfg.enabled = sub == "on";
                changed = true;
                if sub == "on" {
                    let cfg = st.cfg.clone();
                    for q in s.players() {
                        let n = s.player_name(q).unwrap_or_default();
                        acts.extend(st.game.join(&cfg, q, &n));
                    }
                } else {
                    let cfg = st.cfg.clone();
                    let online = Self::online(s);
                    acts.extend(st.game.stop(&cfg, &online));
                }
                format!("§aРежим {}", if sub == "on" { "включён" } else { "выключен" })
            }
            "reload" => match load() {
                Ok(c) => {
                    let (was, now) = (st.cfg.enabled, c.enabled);
                    st.cfg = c;
                    let cfg = st.cfg.clone();
                    if was && !now {
                        let online = Self::online(s);
                        acts.extend(st.game.stop(&cfg, &online));
                    } else if !was && now {
                        for q in s.players() {
                            let n = s.player_name(q).unwrap_or_default();
                            acts.extend(st.game.join(&cfg, q, &n));
                        }
                    }
                    "§aНастройки перечитаны".into()
                }
                Err(e) => format!("§c{e}"),
            },
            _ if !st.cfg.enabled && sub != "info" => "§cРежим выключен: /cham on".into(),
            "start" => {
                if st.game.running() {
                    "§cРаунд уже идёт".into()
                } else {
                    let cfg = st.cfg.clone();
                    let online = Self::online(s);
                    acts.extend(st.game.start(&cfg, &online));
                    "§aСтарт".into()
                }
            }
            "stop" => {
                let cfg = st.cfg.clone();
                let online = Self::online(s);
                acts.extend(st.game.stop(&cfg, &online));
                "§aОстановлено".into()
            }
            "setlobby" | "sethunters" | "setcenter" | "addspawn" => match here {
                None => "§cНе знаю, где ты".into(),
                Some(h) => {
                    changed = true;
                    match sub {
                        "setlobby" => st.cfg.lobby = Some(h),
                        "sethunters" => st.cfg.hunters_room = Some(h),
                        "setcenter" => st.cfg.center = Some(h),
                        _ => st.cfg.spawns.push(h),
                    }
                    format!("§aЗапомнено: {sub} {:.1} {:.1} {:.1} §7(точек прячущихся: {})", h[0], h[1], h[2], st.cfg.spawns.len())
                }
            },
            "clearspawns" => {
                st.cfg.spawns.clear();
                changed = true;
                "§aТочки прячущихся очищены".into()
            }
            "village" => {
                // /cham village [x z] — деревня 200×200 с центром в точке (по умолчанию — где стоишь); из консоли — с x z
                let at = match (a.get(1).and_then(|v| v.parse::<i32>().ok()), a.get(2).and_then(|v| v.parse::<i32>().ok())) {
                    (Some(x), Some(z)) => Some((pos.map_or(0, |q| q.world), x, z)),
                    _ => pos.map(|q| (q.world, q.x.floor() as i32, q.z.floor() as i32)),
                };
                match at {
                    _ if st.build.is_some() => "§cДеревня уже строится".into(),
                    None => "§c/cham village <x> <z>".into(),
                    Some((w, cx, cz)) => {
                        // земля: верхний непустой блок в центре (плоский мир)
                        let ground = (-64..=120).rev().find(|&y| s.get_block(w, cx, y, cz) != 0).unwrap_or(3);
                        let seed = a.get(3).and_then(|v| v.parse::<u64>().ok()).unwrap_or(20261210);
                        let plan = village::generate(seed);
                        let (ox, oz) = (cx - village::W / 2, cz - village::D / 2);
                        st.build = Some(Build { plan, world: w, ox, oy: ground, oz, cursor: 0, changed: 0, by: p });
                        format!("§aСтрою деревню 200×200 вокруг {cx} {cz} (земля y={ground}), по частям — займёт около минуты. Сообщу, когда готово.")
                    }
                }
            }
            "build" => match pos {
                None => "§cНе знаю, где ты".into(),
                Some(q) => {
                    // строитель — в центре арены; строим без замка модуля (тысячи блоков — тики не ждут)
                    let (x, y, z) = (q.x.floor() as i32 - ARENA / 2, q.y.floor() as i32 - 1, q.z.floor() as i32 - ARENA / 2);
                    let seed = st.game.rnd();
                    drop(st);
                    let mut g = Game::new(seed);
                    let mut c = Cfg::default();
                    let n = build_arena(s, &mut g, &mut c, q.world, x, y, z);
                    st = self.st.lock().unwrap();
                    st.cfg.center = c.center;
                    st.cfg.hunters_room = c.hunters_room;
                    st.cfg.spawns = c.spawns;
                    changed = true;
                    format!("§aАрена {ARENA}×{ARENA} построена вокруг тебя (угол {x} {y} {z}, блоков: {n}). Центр, точки прячущихся и комната охотников запомнены. §7Лобби поставь вне арены: /cham setlobby")
                }
            },
            "set" => {
                let v = a.get(2).and_then(|v| v.parse::<u32>().ok());
                match (a.get(1).copied(), v) {
                    (Some(k), Some(v)) if ["min", "max", "wait", "prep", "hunt", "end", "per", "scale", "hits", "miss"].contains(&k) => {
                        match k {
                            "min" => st.cfg.min_players = v.max(2) as usize,
                            "max" => st.cfg.max_players = v.max(2) as usize,
                            "wait" => st.cfg.lobby_wait = v,
                            "prep" => st.cfg.prep = v,
                            "hunt" => st.cfg.hunt = v.max(10),
                            "end" => st.cfg.end = v,
                            "hits" => st.cfg.hits = v.clamp(1, 20),
                            "miss" => st.cfg.miss = v.min(10),
                            "scale" => st.cfg.scale_pct = v.clamp(10, 100),
                            _ => st.cfg.hunters_per = v.max(1) as usize,
                        }
                        changed = true;
                        format!("§a{k} = {v}")
                    }
                    (Some("convert"), _) | (Some("becomehunter"), _) => {
                        st.cfg.caught_becomes_hunter = !st.cfg.caught_becomes_hunter;
                        changed = true;
                        format!("§aПойманный становится охотником: {}", st.cfg.caught_becomes_hunter)
                    }
                    _ => "§c/cham set <min|max|wait|prep|hunt|end|per|scale|hits|miss> <число> | /cham set becomehunter".into(),
                }
            }
            "info" => {
                let c = &st.cfg;
                format!(
                    "§7лобби {:?}, центр {:?}, охотники {:?}, точек {}, игроков {}..{}, ожидание {} с, подготовка {} с, охота {} с, итог {} с, 1 охотник на {}, пойманный → охотник: {}",
                    c.lobby.map(|v| v.map(|f| f as i32)), c.center.map(|v| v.map(|f| f as i32)), c.hunters_room.map(|v| v.map(|f| f as i32)),
                    c.spawns.len(), c.min_players, c.max_players, c.lobby_wait, c.prep, c.hunt, c.end, c.hunters_per, c.caught_becomes_hunter
                )
            }
            _ => "§7/cham [start|stop|on|off|build|setlobby|sethunters|setcenter|addspawn|clearspawns|set …|info|reload]".into(),
        };
        let saved = if changed { save(&st.cfg).err() } else { None };
        if matches!(sub, "on" | "off" | "reload") {
            always_day(s, st.cfg.enabled);
            s.claim_hits(st.cfg.enabled);
            for q in s.players() {
                arena(s, q, st.cfg.enabled);
            }
        }
        drop(st);
        if p < 0 {
            s.log(&reply);
        }
        s.send_message(p, &reply);
        if let Some(e) = saved {
            s.send_message(p, &format!("§cНе сохранилось: {e}"));
        }
        run(s, acts);
        true
    }
}

impl Chameleon {
    /// Охота: рамки прячущихся для пуль, расплата за промахи, осечки.
    fn hunt_tick(s: &Server, st: &mut St, cfg: &Cfg) -> Vec<Act> {
        let mut a = Vec::new();
        if !st.game.running() {
            st.hits.clear();
            st.missed.clear();
            st.jam.clear();
            st.health.clear();
            return a;
        }
        let now = st.ticks;
        if now % 2 == 0 {
            for (&p, r) in &st.game.roles {
                if *r != Role::Hider {
                    continue;
                }
                let Some(pos) = s.player_pos(p) else { continue };
                let q = poses().lock().unwrap().get(&p).map_or(Pose { yaw: pos.yaw, ..Pose::default() }, |x| x.1);
                s.set_hitbox(p, &hitbox(cfg.scale() as f64, q.pose, q.yaw, q.front));
            }
        }
        // патроны у охотника не кончаются
        if now % 40 == 0 && matches!(st.game.phase, Phase::Hunt(_)) {
            for (&p, _) in st.game.roles.iter().filter(|(_, r)| **r == Role::Hunter) {
                if s.get_slot(p, AMMO_SLOT).is_some_and(|i| i.is_empty() || (i.id == AMMO && i.count < 64)) {
                    s.set_slot(p, AMMO_SLOT, None, Item::new(AMMO, 64, 0));
                }
            }
        }
        for (p, n) in std::mem::take(&mut st.missed) {
            if cfg.miss == 0 || st.game.roles.get(&p) != Some(&Role::Hunter) || st.jam.contains_key(&p) {
                continue;
            }
            let Some(seen) = s.player_info(p).map(|i| i.health) else { continue };
            // урон применяется чуть позже: до полсекунды верим своему счёту, а не показанному здоровью
            let have = st.health.get(&p).filter(|(t, _)| now - t < 10).map_or(seen, |(_, h)| h.min(seen));
            let left = have - (n * cfg.miss) as f32;
            if left >= 1.0 {
                st.health.insert(p, (now, left));
                s.damage_player(p, (n * cfg.miss) as f32, "слишком много мимо");
                continue;
            }
            // вместо смерти — осечка: автомат пропадает на время
            st.health.remove(&p);
            st.jam.insert(p, now + JAM);
            for slot in 0..45 {
                if s.get_slot(p, slot).is_some_and(|i| i.id == GUN) {
                    s.set_slot(p, slot, Some(GUN), Item::EMPTY);
                }
            }
            a.push(Act::Heal(p));
            a.push(Act::To(p, format!("§cОсечка! §fСлишком много мимо — автомат вернётся через {} с.", JAM / 20)));
        }
        let back: Vec<i32> = st.jam.iter().filter(|(_, t)| now >= **t).map(|(p, _)| *p).collect();
        for p in back {
            st.jam.remove(&p);
            if matches!(st.game.phase, Phase::Hunt(_)) && st.game.roles.get(&p) == Some(&Role::Hunter) {
                a.push(Act::Arm(p));
                a.push(Act::To(p, "§aАвтомат снова в порядке.".into()));
            }
        }
        a
    }

    /// Часть постройки деревни за тик; Some(итог) — готово (точки уже в настройках).
    fn build_step(s: &Server, st: &mut St) -> Option<String> {
        let b = st.build.as_mut()?;
        let (mut checks, mut sets) = (0, 0);
        while b.cursor < b.plan.cells.len() && checks < BUILD_CHECKS && sets < BUILD_SETS {
            let c = b.plan.cells[b.cursor];
            if c != village::KEEP {
                let (x, y, z) = village::Plan::pos(b.cursor);
                let (wx, wy, wz) = (b.ox + x, b.oy + y, b.oz + z);
                checks += 1;
                if s.get_block(b.world, wx, wy, wz) != c as u32 {
                    s.set_block(b.world, wx, wy, wz, c as u32);
                    sets += 1;
                    b.changed += 1;
                }
            }
            b.cursor += 1;
        }
        if b.cursor < b.plan.cells.len() {
            if st.ticks % 100 == 0 {
                let pct = b.cursor * 100 / b.plan.cells.len();
                s.log(&format!("деревня: {pct}% (блоков поставлено {})", b.changed));
            }
            st.ticks += 1;
            return None;
        }
        // готово: точки режима — в мировые координаты (стоять над блоком, в середине клетки)
        let w = |p: [i32; 3]| [(b.ox + p[0]) as f64 + 0.5, (b.oy + p[1]) as f64, (b.oz + p[2]) as f64 + 0.5];
        st.cfg.center = Some(w(b.plan.center));
        st.cfg.hunters_room = Some(w(b.plan.hunters));
        st.cfg.lobby = Some(w(b.plan.lobby));
        st.cfg.spawns = b.plan.spawns.iter().map(|p| w(*p)).collect();
        Some(format!(
            "§aДеревня 200×200 готова (блоков поставлено {}): угол {} {} {}. Лобби, центр, 24 точки прячущихся и комната охотников запомнены.",
            b.changed, b.ox, b.oy, b.oz
        ))
    }

    /// Арену не ломают и не застраивают: можно только администратору в творческом режиме.
    fn locked(&self, s: &Server, p: Player) -> bool {
        if !self.st.lock().unwrap().cfg.enabled {
            return false;
        }
        !(s.has_perm(p, ADMIN) && s.player_info(p).is_some_and(|i| i.gamemode == 1))
    }
}

module!(Chameleon, "chameleon", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;

    fn cfg() -> Cfg {
        Cfg { enabled: true, lobby: Some([0.0, 5.0, 0.0]), center: Some([10.0, 5.0, 10.0]), hunters_room: Some([10.0, 30.0, 10.0]), spawns: vec![[1.0, 5.0, 1.0], [2.0, 5.0, 2.0]], lobby_wait: 2, prep: 2, hunt: 3, end: 1, ..Cfg::default() }
    }

    fn game(n: i32) -> (Game, Vec<i32>) {
        let mut g = Game::new(42);
        let c = cfg();
        let ps: Vec<i32> = (1..=n).collect();
        for &p in &ps {
            g.join(&c, p, &format!("p{p}"));
        }
        (g, ps)
    }

    #[test]
    fn hunters_count() {
        assert_eq!(Game::hunters_for(2, 4), 1);
        assert_eq!(Game::hunters_for(3, 4), 1);
        assert_eq!(Game::hunters_for(5, 4), 1);
        assert_eq!(Game::hunters_for(10, 4), 2);
        assert_eq!(Game::hunters_for(16, 4), 3);
    }

    #[test]
    fn waiting_needs_min_players() {
        let (mut g, ps) = game(2);
        let c = cfg();
        g.second(&c, &ps);
        assert_eq!(g.phase, Phase::Waiting(None));
    }

    #[test]
    fn full_round_hiders_survive() {
        let (mut g, ps) = game(4);
        let c = cfg();
        // ожидание 2 с → старт
        for _ in 0..3 {
            g.second(&c, &ps);
        }
        assert!(matches!(g.phase, Phase::Prep(_)), "{:?}", g.phase);
        assert_eq!(g.count(Role::Hunter), 1);
        assert_eq!(g.count(Role::Hider), 3);
        for _ in 0..3 {
            g.second(&c, &ps);
        }
        assert!(matches!(g.phase, Phase::Hunt(_)), "{:?}", g.phase);
        let mut won = Vec::new();
        for _ in 0..4 {
            won.extend(g.second(&c, &ps));
        }
        assert!(won.iter().any(|a| matches!(a, Act::All(t) if t.contains("Прячущиеся победили"))));
        assert!(matches!(g.phase, Phase::End(_)));
        for _ in 0..2 {
            g.second(&c, &ps);
        }
        assert!(matches!(g.phase, Phase::Waiting(_)));
        assert!(g.roles.is_empty());
    }

    #[test]
    fn catching_everyone_ends_round() {
        let (mut g, ps) = game(3);
        let c = cfg();
        g.start(&c, &ps);
        let hunter = *g.roles.iter().find(|(_, r)| **r == Role::Hunter).unwrap().0;
        // в подготовку ловить нельзя
        let h1 = *g.roles.iter().find(|(_, r)| **r == Role::Hider).unwrap().0;
        assert!(g.caught(&c, h1, Some(hunter)).is_empty());
        for _ in 0..3 {
            g.second(&c, &ps);
        }
        let hiders: Vec<i32> = g.roles.iter().filter(|(_, r)| **r == Role::Hider).map(|(p, _)| *p).collect();
        let a = g.caught(&c, hiders[0], Some(hunter));
        assert!(a.contains(&Act::Gm(hiders[0], 3)));
        assert!(matches!(g.phase, Phase::Hunt(_)));
        let a = g.caught(&c, hiders[1], Some(hunter));
        assert!(a.iter().any(|a| matches!(a, Act::All(t) if t.contains("Охотники победили"))));
        assert!(matches!(g.phase, Phase::End(_)));
        assert_eq!(g.catches[&hunter], 2);
    }

    #[test]
    fn last_hunter_rotates() {
        let c = cfg();
        let (mut g, ps) = game(3);
        g.start(&c, &ps);
        let first = *g.roles.iter().find(|(_, r)| **r == Role::Hunter).unwrap().0;
        g.finish(&c, false);
        g.stop(&c, &ps);
        g.start(&c, &ps);
        let second = *g.roles.iter().find(|(_, r)| **r == Role::Hunter).unwrap().0;
        assert_ne!(first, second);
    }

    #[test]
    fn hunter_quit_gives_hiders_the_win() {
        let c = cfg();
        let (mut g, ps) = game(3);
        g.start(&c, &ps);
        let hunter = *g.roles.iter().find(|(_, r)| **r == Role::Hunter).unwrap().0;
        let a = g.quit(&c, hunter);
        assert!(a.iter().any(|a| matches!(a, Act::All(t) if t.contains("Прячущиеся победили"))));
    }

    #[test]
    fn late_joiner_watches_and_caught_becomes_hunter() {
        let mut c = cfg();
        c.caught_becomes_hunter = true;
        let (mut g, ps) = game(3);
        g.start(&c, &ps);
        let a = g.join(&c, 99, "late");
        assert!(a.contains(&Act::Gm(99, 3)));
        assert_eq!(g.roles[&99], Role::Watcher);
        for _ in 0..3 {
            g.second(&c, &ps);
        }
        let hunter = *g.roles.iter().find(|(_, r)| **r == Role::Hunter).unwrap().0;
        let hider = *g.roles.iter().find(|(_, r)| **r == Role::Hider).unwrap().0;
        let a = g.caught(&c, hider, Some(hunter));
        assert_eq!(g.roles[&hider], Role::Hunter);
        assert!(a.contains(&Act::Arm(hider)));
    }

    #[test]
    fn rejoin_keeps_role_and_respawn_returns_to_arena() {
        let c = cfg();
        let (mut g, ps) = game(3);
        g.start(&c, &ps);
        let hider = *g.roles.iter().find(|(_, r)| **r == Role::Hider).unwrap().0;
        // повторное /cham on — роли те же
        assert!(g.join(&c, hider, "x").is_empty());
        assert_eq!(g.roles[&hider], Role::Hider);
        // погиб в подготовку: не выбывает, после возрождения — на точку прячущихся
        assert!(g.died(&c, hider).is_empty());
        assert_eq!(g.roles[&hider], Role::Hider);
        let a = g.respawned(&c, hider);
        assert!(a.iter().any(|a| matches!(a, Act::Tp(p, s) if *p == hider && c.spawns.contains(s))));
        for _ in 0..3 {
            g.second(&c, &ps);
        }
        // в охоту погиб — выбыл, возрождается наблюдателем в центре
        let a = g.died(&c, hider);
        assert!(a.iter().any(|a| matches!(a, Act::All(t) if t.contains("выбыл"))));
        let a = g.respawned(&c, hider);
        assert!(a.contains(&Act::Tp(hider, c.center.unwrap())) && a.contains(&Act::Gm(hider, 3)));
    }

    #[test]
    fn hiders_go_white_and_get_their_skin_back() {
        let c = cfg();
        let (mut g, ps) = game(3);
        let a = g.start(&c, &ps);
        let hiders: Vec<i32> = g.roles.iter().filter(|(_, r)| **r == Role::Hider).map(|(p, _)| *p).collect();
        let hunter = *g.roles.iter().find(|(_, r)| **r == Role::Hunter).unwrap().0;
        for h in &hiders {
            assert!(a.contains(&Act::Skin(*h, true)) && a.contains(&Act::Tag(*h, false)));
        }
        assert!(!a.contains(&Act::Skin(hunter, true)), "охотник остаётся в своём скине");
        for _ in 0..3 {
            g.second(&c, &ps);
        }
        // пойманный — снова свой скин и ник
        let a = g.caught(&c, hiders[0], Some(hunter));
        assert!(a.contains(&Act::Skin(hiders[0], false)) && a.contains(&Act::Tag(hiders[0], true)));
        // конец раунда → лобби: всем своё
        g.finish(&c, false);
        let mut a = Vec::new();
        for _ in 0..3 {
            a.extend(g.second(&c, &ps));
        }
        assert!(a.contains(&Act::Skin(hiders[1], false)) && a.contains(&Act::Tag(hiders[1], true)));
        // остановка тоже возвращает
        g.start(&c, &ps);
        let a = g.stop(&c, &ps);
        assert!(ps.iter().all(|p| a.contains(&Act::Skin(*p, false))));
    }

    #[test]
    fn hiders_small_and_paint_only_in_prep() {
        let c = cfg();
        let (mut g, ps) = game(3);
        let a = g.start(&c, &ps);
        let hider = *g.roles.iter().find(|(_, r)| **r == Role::Hider).unwrap().0;
        let hunter = *g.roles.iter().find(|(_, r)| **r == Role::Hunter).unwrap().0;
        assert!(a.contains(&Act::Scale(hider, 0.35)) && a.contains(&Act::Paint(hider, true, c.prep + c.hunt)));
        assert!(g.can_paint(hider) && !g.can_paint(hunter));
        // зашедший посреди раунда видит прячущихся маленькими
        let a = g.join(&c, 77, "late");
        assert!(a.contains(&Act::ScaleTo(77, hider, 0.35)));
        let mut a = Vec::new();
        for _ in 0..3 {
            a.extend(g.second(&c, &ps));
        }
        assert!(!a.contains(&Act::Paint(hider, false, 0)), "в охоту красить можно");
        assert!(matches!(g.phase, Phase::Hunt(_)) && g.can_paint(hider));
        let a = g.caught(&c, hider, Some(hunter));
        assert!(a.contains(&Act::Scale(hider, 1.0)) && a.contains(&Act::Paint(hider, false, 0)) && !g.can_paint(hider));
        // прячущийся вышел посреди раунда — у остальных снова обычный
        let other = *g.roles.iter().find(|(p, r)| **r == Role::Hider && **p != hider).unwrap().0;
        let a = g.quit(&c, other);
        assert!(a.contains(&Act::ScaleName(format!("p{other}"), 1.0)));
    }

    #[test]
    fn hitbox_follows_the_model() {
        let span = |pose, yaw: f32| {
            let b = hitbox(0.35, pose, yaw, false);
            let f = |i: usize, lo: bool| b.iter().map(|x| x[i]).fold(if lo { f64::MAX } else { f64::MIN }, |m, v| if lo { m.min(v) } else { m.max(v) });
            [f(0, true), f(1, true), f(2, true), f(3, false), f(4, false), f(5, false)]
        };
        let stand = span(0, 0.0);
        assert!((stand[4] - 0.656).abs() < 0.01 && stand[3] < 0.2 && stand[5] < 0.1, "{stand:?}");
        // лёжа: низко и длинно вдоль взгляда; повернулся на 90° — длинно поперёк
        let lie = span(3, 0.0);
        assert!(lie[4] < 0.17 && lie[5] - lie[2] > 0.6 && lie[3] - lie[0] < 0.4, "{lie:?}");
        let lie = span(3, 90.0);
        assert!(lie[3] - lie[0] > 0.6 && lie[5] - lie[2] < 0.4, "{lie:?}");
        let cube = span(4, 0.0);
        assert!((cube[4] - 0.295).abs() < 0.01 && (cube[3] - 0.152).abs() < 0.01, "{cube:?}");
        assert!(span(2, 0.0)[3] > 0.24, "звезда шире");
    }

    #[test]
    fn pose_packet() {
        let mut d = vec![3u8];
        d.extend_from_slice(&(-90f32).to_be_bytes());
        assert_eq!(pose_parse(&d), Some(Pose { pose: 3, yaw: 270.0, at: None, front: false }));
        let mut full = d.clone();
        full.extend_from_slice(&10.5f64.to_be_bytes());
        full.extend_from_slice(&(-3.25f64).to_be_bytes());
        full.push(1);
        let q = pose_parse(&full).unwrap();
        assert_eq!(q, Pose { pose: 3, yaw: 270.0, at: Some((10.5, -3.25)), front: true });
        let j: serde_json::Value = serde_json::from_slice(&pose_msg("A", &q)).unwrap();
        assert!(j["x"] == 10.5 && j["z"] == -3.25 && j["front"] == true && j["pose"] == 3);
        full[5..13].copy_from_slice(&f64::NAN.to_be_bytes());
        assert_eq!(pose_parse(&full), None);
        d[0] = 5;
        assert_eq!(pose_parse(&d), None);
        assert_eq!(pose_parse(&[1, 0]), None);
        assert_eq!(pose_parse(&[1, 0x7F, 0xC0, 0, 0]), None);
    }
}
