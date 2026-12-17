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

/// Режим по числу игроков: своя очередь и своя карта.
pub struct Mode {
    pub id: &'static str,
    pub name: &'static str,
    pub min: usize,
    pub max: usize,
    /// половина карты (блоков от центра); 100 — вся деревня
    pub half: i32,
    icon: &'static str,
    color: &'static str,
    desc: &'static str,
}

pub const MODES: [Mode; 3] = [
    Mode { id: "4", name: "На 4 игроков", min: 3, max: 4, half: 45, icon: "sword", color: "#3FD0A0", desc: "До 4 игроков: 1 охотник, маленькая карта" },
    Mode { id: "8", name: "На 8 игроков", min: 5, max: 8, half: 70, icon: "rifle", color: "#5A8CFF", desc: "До 8 игроков: 2 охотника, средняя карта" },
    Mode { id: "16", name: "На 16 игроков", min: 8, max: 16, half: 100, icon: "party", color: "#B05AFF", desc: "До 16 игроков: 4 охотника, большая карта" },
];
/// режим на всей деревне — его карта записана прямо в настройках (lobby, center…)
const BIG: usize = 2;
/// компас в лобби: ПКМ — меню режимов
const COMPASS: i16 = 345;

/// Карта режима.
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct Points {
    /// мир карты: 0 — обычный, от 12 — world_mapN
    pub world: u32,
    pub hunters_room: Option<[f64; 3]>,
    pub center: Option<[f64; 3]>,
    pub spawns: Vec<[f64; 3]>,
}

/// Карта из своего мира (tools/cham_map.py): у каждого режима — отдельная копия со своими границами.
#[derive(Serialize, Deserialize, Clone, Debug, Default)]
#[serde(default)]
pub struct Map {
    pub id: String,
    pub name: String,
    /// играют на ней
    pub on: bool,
    /// режим ("4", "8", "16") → где что
    pub rooms: std::collections::BTreeMap<String, Points>,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
#[serde(default)]
pub struct Cfg {
    pub enabled: bool,
    /// карты; перед каждым раундом — случайная, кроме прошлой. Ни одной включённой — играют на деревнях ниже
    pub maps: Vec<Map>,
    /// карта, на которой идёт раунд (St::room): мир и название
    #[serde(skip)]
    pub world: u32,
    #[serde(skip)]
    pub map: String,
    /// где ждут раунда
    pub lobby: Option<[f64; 3]>,
    /// закрытая комната охотников на время подготовки
    pub hunters_room: Option<[f64; 3]>,
    /// центр арены: сюда выходят охотники и зрители
    pub center: Option<[f64; 3]>,
    /// точки появления прячущихся (по кругу)
    pub spawns: Vec<[f64; 3]>,
    /// карты режимов поменьше ("4", "8"); нет — играют на общей по очереди
    pub arenas: std::collections::BTreeMap<String, Points>,
    /// для режима на 4: сколько игроков хватает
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
            maps: Vec::new(),
            world: 0,
            map: String::new(),
            lobby: None,
            hunters_room: None,
            center: None,
            spawns: Vec::new(),
            arenas: Default::default(),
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

/// Оповещение (справа сверху): вид — info, good, bad, warn, hunter, hider.
#[derive(Clone, Debug, PartialEq)]
pub struct Note {
    pub kind: &'static str,
    pub title: String,
    pub text: String,
}

fn note(kind: &'static str, title: impl Into<String>, text: impl Into<String>) -> Note {
    Note { kind, title: title.into(), text: text.into() }
}

impl Note {
    #[cfg(test)]
    fn has(&self, t: &str) -> bool {
        self.title.contains(t) || self.text.contains(t)
    }
    fn json(&self) -> Vec<u8> {
        serde_json::json!({ "kind": self.kind, "title": self.title, "text": self.text }).to_string().into_bytes()
    }
}

/// Что сделать на сервере (логика отдельно от сервера — её проверяют тесты).
#[derive(Clone, Debug, PartialEq)]
pub enum Act {
    /// оповещение всем в этом режиме
    All(Note),
    To(i32, Note),
    /// на карту в другом мире
    Go(i32, u32, [f64; 3]),
    /// бессмертие (охотник)
    Immortal(i32, bool),
    /// в точку обычного мира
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
    /// Настройки режима i: его карта и число игроков.
    pub fn room(&self, i: usize) -> Cfg {
        let m = &MODES[i];
        let mut c = self.clone();
        c.min_players = if i == 0 { self.min_players.clamp(2, m.max) } else { m.min };
        c.max_players = m.max;
        c.hunters_per = 3;
        if let Some(p) = self.arenas.get(m.id).filter(|_| i != BIG) {
            c.center = p.center;
            c.hunters_room = p.hunters_room;
            c.spawns = p.spawns.clone();
        }
        c
    }

    /// Перенести на карту раунда.
    fn go(&self, p: i32, at: [f64; 3]) -> Act {
        if self.world == 0 { Act::Tp(p, at) } else { Act::Go(p, self.world, at) }
    }

    /// Играет на общей карте.
    fn shared(&self, i: usize) -> bool {
        i == BIG || !self.arenas.contains_key(MODES[i].id)
    }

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
    /// кто выиграл последний раунд (охотники — true)
    pub won: bool,
    seed: u64,
}

fn igrokov(n: usize) -> String {
    format!("{n} {}", if n % 10 == 1 && n % 100 != 11 { "игрок" } else if (2..=4).contains(&(n % 10)) && !(12..=14).contains(&(n % 100)) { "игрока" } else { "игроков" })
}

fn mmss(s: u32) -> String {
    format!("{}:{:02}", s / 60, s % 60)
}

impl Game {
    pub fn new(seed: u64) -> Game {
        Game { phase: Phase::Waiting(None), roles: HashMap::new(), names: HashMap::new(), last_hunters: HashSet::new(), catches: HashMap::new(), dead: HashSet::new(), won: false, seed: seed | 1 }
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
            a.push(Act::Immortal(p, false));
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
                a.push(cfg.go(p, c));
            }
            a.push(Act::To(p, note("info", "Раунд уже идёт", "Посмотри со стороны — следующий начнётся сам.")));
        } else {
            // он уже в лобби (вход или выход из другого режима) — не переставлять
            a.extend([Act::Gm(p, 2), Act::Clear(p), Act::Heal(p)]);
            a.push(Act::To(p, note("good", "Ты в очереди", format!("Начнём, когда наберётся {}. Компас — сменить режим.", igrokov(cfg.min_players.max(2))))));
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
            a.push(Act::All(note("warn", "Мало игроков", "Для раунда нужно хотя бы двое.")));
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
            a.push(Act::Immortal(p, hunter));
            if hunter {
                if let Some(r) = cfg.hunters_room.or(cfg.lobby) {
                    a.push(cfg.go(p, r));
                }
                a.push(Act::To(p, note("hunter", "Ты — охотник", format!("Жди {} с, пока прячущиеся маскируются. Ты бессмертен.", cfg.prep))));
            } else {
                let spot = if cfg.spawns.is_empty() { cfg.center } else { Some(cfg.spawns[k % cfg.spawns.len()]) };
                k += 1;
                if let Some(s) = spot {
                    a.push(cfg.go(p, s));
                }
                a.push(Act::Skin(p, true));
                a.push(Act::Tag(p, false));
                a.push(Act::Scale(p, cfg.scale()));
                a.push(Act::Paint(p, true, cfg.prep + cfg.hunt));
                a.push(Act::To(p, note("hider", "Ты прячешься", format!("{} с, чтобы найти место и раскраситься. Z — краски, X — позы, Shift — слезть со стены.", cfg.prep))));
            }
        }
        for &p in &watchers {
            self.roles.insert(p, Role::Watcher);
            a.push(Act::Gm(p, 3));
            if let Some(c) = cfg.center.or_else(|| cfg.spawns.first().copied()) {
                a.push(cfg.go(p, c));
            }
            a.push(Act::To(p, note("info", "Мест нет", "Этот раунд смотришь со стороны.")));
        }
        let hn: Vec<String> = ps.iter().filter(|p| hunters.contains(p)).map(|p| self.name(*p)).collect();
        let start = if cfg.map.is_empty() { "Раунд начался".to_string() } else { format!("Карта: {}", cfg.map) };
        a.push(Act::All(note("info", start, format!("Охотники: {}. Прячущихся: {}.", hn.join(", "), ps.len() - hn.len()))));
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
                a.push(cfg.go(p, c));
            }
            a.push(Act::Arm(p));
            a.push(Act::To(p, note("hunter", "Автомат у тебя", "ЛКМ — огонь, ПКМ — прицел, R — перезарядка. Пуля в блок — минус сердце.")));
        }
        a.push(Act::All(note("hunter", "Охота началась", format!("У охотников {}.", mmss(cfg.hunt)))));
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
        self.won = hunters_won;
        if hunters_won {
            a.push(Act::All(note("hunter", "Охотники победили!", "Все прячущиеся пойманы.")));
        } else {
            a.push(Act::All(note("hider", "Прячущиеся победили!", format!("Дожили: {}", alive.join(", ")))));
        }
        if let Some((p, n)) = self.catches.iter().max_by_key(|(p, n)| (**n, -**p)) {
            a.push(Act::All(note("info", "Лучший охотник", format!("{} — поймано {n}", self.name(*p)))));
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
                a.push(Act::All(note("warn", format!("{who} пойман"), format!("Нашёл {}", self.name(h)))));
            }
            None => a.push(Act::All(note("warn", format!("{who} выбыл"), "")))
        }
        if cfg.caught_becomes_hunter {
            self.roles.insert(p, Role::Hunter);
            a.push(Act::Gm(p, 2));
            a.push(Act::Heal(p));
            a.push(Act::Arm(p));
            a.push(Act::Immortal(p, true));
            a.push(Act::To(p, note("hunter", "Теперь ты охотник", "")));
        } else {
            self.roles.insert(p, Role::Caught);
            a.push(Act::Gm(p, 3));
            a.push(Act::To(p, note("bad", "Тебя поймали", "Смотри, как прячутся остальные.")));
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
                        a.push(Act::All(note("warn", "Старт отменён", "Игроков меньше нужного.")));
                    }
                    self.phase = Phase::Waiting(None);
                } else {
                    // все места заняты — ждать нечего
                    let l = left.unwrap_or(cfg.lobby_wait);
                    let l = if n >= cfg.max_players { l.min(5) } else { l };
                    if left.is_none() {
                        a.push(Act::All(note("good", "Скоро начало", format!("Раунд через {l} с."))));
                    }
                    if l == 0 {
                        a.extend(self.start(cfg, online));
                    } else {
                        self.phase = Phase::Waiting(Some(l - 1));
                    }
                }
            }
            Phase::Prep(l) => {
                if l == 0 {
                    a.extend(self.begin_hunt(cfg));
                } else {
                    self.phase = Phase::Prep(l - 1);
                }
            }
            Phase::Hunt(l) => {
                if l == 0 {
                    a.extend(self.finish(cfg, false));
                } else {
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
        let mut a = vec![Act::All(note("warn", "Раунд остановлен", ""))];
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
            a.push(cfg.go(p, c));
        }
        match self.roles.get(&p) {
            Some(Role::Caught | Role::Watcher) => a.push(Act::Gm(p, 3)),
            Some(Role::Hunter) if matches!(self.phase, Phase::Hunt(_)) => {
                a.push(Act::Immortal(p, true));
                a.push(Act::Heal(p));
                a.push(Act::Arm(p));
            }
            Some(_) => a.push(Act::Heal(p)),
            None => {}
        }
        a
    }

    /// Панель раунда сверху экрана (MC189|Round) для игрока p; n — сколько в режиме.
    pub fn hud(&self, cfg: &Cfg, mode: usize, p: i32, n: usize, busy: bool) -> serde_json::Value {
        let (state, left, total) = match self.phase {
            Phase::Waiting(None) if busy => ("busy", -1, 0),
            Phase::Waiting(None) => ("wait", -1, 0),
            Phase::Waiting(Some(l)) => ("start", l as i64, cfg.lobby_wait),
            Phase::Prep(l) => ("prep", l as i64, cfg.prep),
            Phase::Hunt(l) => ("hunt", l as i64, cfg.hunt),
            Phase::End(l) => ("end", l as i64, cfg.end),
        };
        let role = match self.roles.get(&p) {
            Some(Role::Hider) => "hider",
            Some(Role::Hunter) => "hunter",
            Some(_) => "watch",
            None => "",
        };
        serde_json::json!({
            "state": state, "left": left, "total": total, "role": role, "mode": MODES[mode].name, "n": n, "need": cfg.min_players.max(2),
            "max": cfg.max_players, "hiders": self.count(Role::Hider), "caught": self.count(Role::Caught), "hunters": self.count(Role::Hunter),
            "won": if self.won { "hunters" } else { "hiders" },
        })
    }

    pub fn status(&self) -> String {
        let ph = match self.phase {
            Phase::Waiting(None) => "ждём игроков".to_string(),
            Phase::Waiting(Some(l)) => format!("старт через {l} с"),
            Phase::Prep(l) => format!("подготовка, {l} с"),
            Phase::Hunt(l) => format!("охота, {}", mmss(l)),
            Phase::End(l) => format!("итог, {l} с"),
        };
        format!("§f{ph} §7· охотников {} · прячущихся {} · поймано {}", self.count(Role::Hunter), self.count(Role::Hider), self.count(Role::Caught))
    }
}

// ---------- модуль ----------

struct St {
    cfg: Cfg,
    /// карта каждого режима на ближайший раунд (id); None — ещё не выбрана или карт нет
    pick: [Option<String>; 3],
    /// по режиму из MODES
    rooms: [Game; 3],
    /// кто в каком режиме (очередь или раунд)
    member: HashMap<i32, usize>,
    /// кому и на каком тике открыть меню режимов (только зашёл)
    menu_at: HashMap<i32, u64>,
    ticks: u64,
    /// идёт постройка деревни (/cham village): ставится по частям в тиках
    build: Option<Build>,
    /// охота: сколько раз попали в прячущегося; пули мимо за этот тик; у кого осечка (до какого тика);
    /// здоровье охотника с учётом ещё не применённого урона (когда, сколько)
    hits: HashMap<i32, u32>,
    missed: HashMap<i32, u32>,
    jam: HashMap<i32, u64>,
    /// охотник без автомата (сколько проверок подряд)
    unarmed: HashMap<i32, u32>,
    health: HashMap<i32, (u64, f32)>,
}

impl St {
    fn room(&self, p: i32) -> Option<&Game> {
        self.member.get(&p).map(|&i| &self.rooms[i])
    }
    fn role(&self, p: i32) -> Option<Role> {
        self.room(p)?.roles.get(&p).copied()
    }
    /// Кто в режиме i.
    fn members(&self, i: usize) -> Vec<i32> {
        let mut v: Vec<i32> = self.member.iter().filter(|(_, m)| **m == i).map(|(p, _)| *p).collect();
        v.sort();
        v
    }
    /// Выбранная карта режима i (выключили посреди раунда — доиграют на ней).
    fn map(&self, i: usize) -> Option<(&Map, &Points)> {
        let id = self.pick[i].as_deref()?;
        let m = self.cfg.maps.iter().find(|m| m.id == id)?;
        Some((m, m.rooms.get(MODES[i].id)?))
    }
    /// Выбрать карту для следующего раунда: случайную, но не ту же, если есть другие.
    fn repick(&mut self, i: usize) {
        let mut v: Vec<String> = self.cfg.maps.iter().filter(|m| m.on && m.rooms.contains_key(MODES[i].id)).map(|m| m.id.clone()).collect();
        if v.len() > 1 {
            v.retain(|id| Some(id) != self.pick[i].as_ref());
        }
        self.pick[i] = if v.is_empty() { None } else { Some(v.swap_remove((self.rooms[i].rnd() % v.len() as u64) as usize)) };
    }
    /// Карта есть (посреди раунда не меняем: его доигрывают там, где начали).
    fn ready(&mut self, i: usize) {
        if !self.map(i).is_some_and(|(m, _)| m.on) && matches!(self.rooms[i].phase, Phase::Waiting(_)) {
            self.repick(i);
        }
    }
    /// Настройки режима i вместе с его картой.
    fn setup(&self, i: usize) -> Cfg {
        let mut c = self.cfg.room(i);
        if let Some((m, p)) = self.map(i) {
            (c.world, c.map) = (p.world, m.name.clone());
            (c.center, c.hunters_room, c.spawns) = (p.center, p.hunters_room, p.spawns.clone());
        }
        c
    }
    /// Где играет режим i, если там может играть и другой: мир карты или общая деревня.
    fn place(&self, i: usize) -> Option<u32> {
        match self.map(i) {
            Some((_, p)) => Some(p.world),
            None => self.cfg.shared(i).then_some(0),
        }
    }
    /// Общую карту сейчас занимает другой режим.
    fn busy(&self, i: usize) -> bool {
        self.place(i).is_some_and(|w| (0..3).any(|k| k != i && self.place(k) == Some(w) && !matches!(self.rooms[k].phase, Phase::Waiting(_))))
    }
    /// Сделать что-то с режимом i: оповещения «всем» — тем, кто в нём.
    fn with(&mut self, i: usize, f: impl FnOnce(&mut Game, &Cfg, &[i32]) -> Vec<Act>) -> Vec<Act> {
        self.ready(i);
        let (cfg, who) = (self.setup(i), self.members(i));
        let played = !matches!(self.rooms[i].phase, Phase::Waiting(_));
        let acts = f(&mut self.rooms[i], &cfg, &who);
        if played && matches!(self.rooms[i].phase, Phase::Waiting(_)) {
            self.repick(i); // раунд кончился — следующий на другой карте
        }
        let mut out = Vec::new();
        for a in acts {
            match a {
                Act::All(n) => out.extend(who.iter().map(|&p| Act::To(p, n.clone()))),
                a => out.push(a),
            }
        }
        out
    }
    /// Зашёл на сервер: лобби и меню режимов.
    fn hello(&mut self, p: i32) -> Vec<Act> {
        let mut a = Vec::new();
        if self.member.contains_key(&p) {
            return a;
        }
        Game::to_lobby(&self.cfg, p, &mut a);
        a.push(Act::To(p, note("info", "Хамелеон", "Раскрась себя под карту и спрячься — или найди всех. Выбери режим: компас, ПКМ.")));
        self.menu_at.insert(p, self.ticks + 40);
        a
    }
    /// Уйти из режима (в лобби или с сервера).
    fn leave(&mut self, p: i32, lobby: bool) -> Vec<Act> {
        let Some(i) = self.member.remove(&p) else { return Vec::new() };
        let played = self.rooms[i].roles.contains_key(&p);
        let mut a = self.with(i, |g, c, _| g.quit(c, p));
        if lobby {
            if played {
                a.extend([Act::Skin(p, false), Act::Tag(p, true), Act::Scale(p, 1.0), Act::Paint(p, false, 0), Act::Immortal(p, false)]);
            }
            Game::to_lobby(&self.cfg, p, &mut a);
        }
        a
    }
    /// Выбрал режим i.
    fn enter(&mut self, p: i32, name: &str, i: usize) -> Vec<Act> {
        if self.member.get(&p) == Some(&i) {
            return vec![Act::To(p, note("info", MODES[i].name, "Ты уже в этом режиме."))];
        }
        self.ready(i);
        if self.setup(i).center.is_none() && self.cfg.spawns.is_empty() {
            return vec![Act::To(p, note("warn", MODES[i].name, "Карта ещё не построена."))];
        }
        if !self.rooms[i].running() && self.members(i).len() >= MODES[i].max {
            return vec![Act::To(p, note("warn", "Мест нет", "Выбери другой режим или подожди."))];
        }
        let mut a = self.leave(p, true);
        self.menu_at.remove(&p);
        self.member.insert(p, i);
        a.extend(self.with(i, |g, c, _| g.join(c, p, name)));
        a
    }
    /// Меню режимов (окно клиента ModeSelect).
    fn menu(&self, p: i32) -> Vec<u8> {
        let mut m: Vec<serde_json::Value> = (0..3)
            .map(|i| {
                let n = self.members(i).len();
                let here = self.member.get(&p) == Some(&i);
                let state = match self.rooms[i].phase {
                    Phase::Waiting(None) => format!("ждём игроков: {n} из {}", self.setup(i).min_players),
                    Phase::Waiting(Some(l)) => format!("начало через {l} с"),
                    Phase::Prep(_) | Phase::Hunt(_) => "идёт раунд — можно посмотреть".into(),
                    Phase::End(_) => "раунд заканчивается".into(),
                };
                let mut j = serde_json::json!({ "id": format!("cham:{}", MODES[i].id), "name": MODES[i].name, "icon": MODES[i].icon, "color": MODES[i].color, "desc": format!("{}. {}Сейчас {state}", MODES[i].desc, self.map(i).map_or(String::new(), |(m, _)| format!("Карта «{}». ", m.name))), "online": n });
                if here {
                    j["badge"] = "new".into();
                    j["badge_text"] = "Ты здесь".into();
                } else if self.rooms[i].running() {
                    j["badge"] = "event".into();
                    j["badge_text"] = "Идёт раунд".into();
                }
                j
            })
            .collect();
        if self.member.contains_key(&p) {
            m.push(serde_json::json!({ "id": "cham:leave", "name": "В лобби", "icon": "bed", "color": "#C0392B", "desc": "Выйти из режима" }));
        }
        serde_json::json!({ "title": "Хамелеон", "modes": m }).to_string().into_bytes()
    }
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
    /// карта какого режима
    mode: usize,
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
        Chameleon { st: Mutex::new(St { cfg: Cfg::default(), pick: Default::default(), rooms: [Game::new(seed), Game::new(seed ^ 0x5bd1e995), Game::new(seed ^ 0x27d4eb2f)], member: HashMap::new(), menu_at: HashMap::new(), ticks: 0, build: None, hits: HashMap::new(), missed: HashMap::new(), jam: HashMap::new(), unarmed: HashMap::new(), health: HashMap::new() }) }
    }
}

/// Точка появления сервера = лобби режима: игрок входит сразу туда, без второго переноса.
fn sethub(s: &Server, c: &Cfg) {
    if let Some(l) = c.lobby.filter(|_| c.enabled) {
        s.run_command(None, &format!("sethub {} {} {}", l[0], l[1], l[2]));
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
            Act::All(n) => {
                for p in s.players() {
                    s.send_plugin(p, "MC189|Toast", &n.json());
                }
            }
            Act::To(p, n) => {
                s.send_plugin(p, "MC189|Toast", &n.json());
            }
            Act::Immortal(p, on) => {
                s.set_immortal(p, on);
            }
            Act::Log(t) => s.log(&t),
            Act::Tp(p, c) => {
                if !s.move_to_world(p, 0, c[0], c[1], c[2]) {
                    s.move_to(p, c[0], c[1], c[2]); // ядро старше карт
                }
            }
            Act::Go(p, w, c) => {
                if !s.move_to_world(p, w, c[0], c[1], c[2]) {
                    s.log(&format!("карта: мира {w} нет — нужно обновить ядро сервера"));
                }
            }
            Act::Gm(p, g) => {
                if g == 3 {
                    pose_reset(s, p);
                }
                s.set_gamemode(p, g);
            }
            Act::Clear(p) => {
                pose_reset(s, p); // начало раунда и лобби
                if let Some(n) = s.player_name(p) {
                    // наблюдатель мог выбрать позу у себя — о ней сервер не знает
                    s.send_plugin(p, "MC189|Pose", &pose_msg(&n, &Pose::default()));
                }
                s.clear_inventory(p);
            }
            Act::HealBy(p, n) => {
                s.heal(p, n as f32);
            }
            Act::Heal(p) => {
                s.heal(p, 0.0);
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
}

impl Module for Chameleon {
    fn enable(&self, s: &Server) {
        s.register_command("cham", "мини-режим «Хамелеон»: /cham — состояние");
        let mut st = self.st.lock().unwrap();
        match load() {
            Ok(c) => st.cfg = c,
            Err(e) => s.log(&format!("настройки не приняты: {e}")),
        }
        sethub(s, &st.cfg);
        if st.cfg.enabled {
            s.log("режим «Хамелеон» включён");
            always_day(s, true);
            s.claim_hits(true);
            for p in s.players() {
                let acts = st.hello(p);
                arena(s, p, true);
                run(s, acts);
            }
        }
    }

    /// Выгрузка или перезагрузка модуля посреди раунда: вернуть скины и ники, раунд остановить.
    fn disable(&self, s: &Server) {
        let mut st = self.st.lock().unwrap();
        let mut a = Vec::new();
        for g in st.rooms.iter_mut() {
            g.restore_all(&mut a);
            g.roles.clear();
        }
        st.member.clear();
        drop(st);
        run(s, a);
    }

    fn join(&self, s: &Server, p: Player) {
        let mut st = self.st.lock().unwrap();
        if !st.cfg.enabled {
            return;
        }
        let acts = st.hello(p);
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
        st.menu_at.remove(&p);
        let acts = st.leave(p, false);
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
        let mut acts = Vec::new();
        // погиб: прячущийся в охоту выбывает; после возрождения (ядро ставит в хаб) — обратно на арену по роли
        for i in 0..3 {
            if !st.rooms[i].running() {
                continue;
            }
            let ps: Vec<i32> = st.rooms[i].roles.keys().copied().collect();
            for p in ps {
                match s.player_info(p) {
                    Some(n) if n.health <= 0.0 => acts.extend(st.with(i, |g, c, _| g.died(c, p))),
                    Some(_) if st.rooms[i].dead.contains(&p) => acts.extend(st.with(i, |g, c, _| g.respawned(c, p))),
                    _ => {}
                }
            }
        }
        acts.extend(Self::hunt_tick(s, &mut st));
        // только зашёл — меню режимов
        let now = st.ticks;
        let open: Vec<i32> = st.menu_at.iter().filter(|(_, t)| now >= **t).map(|(p, _)| *p).collect();
        for p in open {
            st.menu_at.remove(&p);
            s.send_plugin(p, "MC189|Modes", &st.menu(p));
        }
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
            for i in 0..3 {
                if st.busy(i) && matches!(st.rooms[i].phase, Phase::Waiting(_)) {
                    st.rooms[i].phase = Phase::Waiting(None); // общую карту занял другой режим — ждём
                    continue;
                }
                if !st.members(i).is_empty() || !matches!(st.rooms[i].phase, Phase::Waiting(_)) {
                    acts.extend(st.with(i, |g, c, who| g.second(c, who)));
                }
            }
            for p in s.players() {
                let j = match st.member.get(&p) {
                    Some(&i) => st.rooms[i].hud(&st.setup(i), i, p, st.members(i).len(), st.busy(i)),
                    None => serde_json::json!({ "state": "lobby" }),
                };
                s.send_plugin(p, "MC189|Round", j.to_string().as_bytes());
                // не в раунде — компас в руке
                if st.role(p).is_none()
                    && s.get_slot(p, HOTBAR).is_some_and(|i| i.is_empty())
                    && !(0..45).any(|k| s.get_slot(p, k).is_some_and(|i| i.id == COMPASS))
                {
                    s.set_slot(p, HOTBAR, Some(-1), Item::new(COMPASS, 1, 0));
                }
            }
        }
        drop(st);
        run(s, acts);
    }

    /// MC189|PaintC от прячущегося: 1 — пиксели (u16 n, n × (u16 пиксель, r, g, b)), 2 — снова белый.
    fn plugin_message(&self, s: &Server, p: Player, channel: &str, data: &[u8]) -> bool {
        if channel == "MC189|ModesC" {
            let Some(id) = std::str::from_utf8(data).ok().and_then(|t| t.strip_prefix("cham:")) else { return false };
            self.choose(s, p, id);
            return true;
        }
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
            st.cfg.enabled && st.room(p).is_some_and(|g| g.can_paint(p))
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

    /// Автомат в раунде и компас не выбросить; компас ПКМ — меню режимов.
    fn use_item(&self, s: &Server, p: Player, kind: u32, _slot: i32, item: Item) -> bool {
        if !matches!(item.id, GUN | AMMO | COMPASS) {
            return false;
        }
        let st = self.st.lock().unwrap();
        if !st.cfg.enabled {
            return false;
        }
        let role = st.role(p);
        if item.id == COMPASS {
            if role.is_some() {
                return false;
            }
            if kind == use_kind::RIGHT {
                s.send_plugin(p, "MC189|Modes", &st.menu(p));
            }
            return true;
        }
        kind == use_kind::DROP && role == Some(Role::Hunter)
    }

    /// Пуля: в прячущегося — ранен или пойман, в блок — промах (разбирает тик).
    fn bullet_hit(&self, s: &Server, shooter: Player, hit: &Hit) {
        let mut st = self.st.lock().unwrap();
        let room = st.member.get(&shooter).copied();
        if !st.cfg.enabled || !st.room(shooter).is_some_and(|g| matches!(g.phase, Phase::Hunt(_))) || st.role(shooter) != Some(Role::Hunter) {
            return;
        }
        if hit.kind == Hit::BLOCK {
            *st.missed.entry(shooter).or_default() += 1;
            return;
        }
        if hit.kind != Hit::PLAYER || st.member.get(&hit.player).copied() != room || st.role(hit.player) != Some(Role::Hider) {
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
            acts = st.with(room.unwrap_or(0), |g, c, _| g.caught(c, hit.player, Some(shooter)));
        } else {
            acts.push(Act::To(hit.player, note("bad", "В тебя попали!", format!("{n} из {need} — беги или замри."))));
            acts.push(Act::To(shooter, note("good", "Попал!", format!("{n} из {need}, +2 сердца."))));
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
        if name == "spawn" && p >= 0 {
            // в раунде с карты не уйти
            let st = self.st.lock().unwrap();
            let busy = st.cfg.enabled && matches!(st.role(p), Some(Role::Hider | Role::Hunter));
            drop(st);
            if busy {
                run(s, vec![Act::To(p, note("warn", "Идёт раунд", "Выйти из него: /cham leave"))]);
            }
            return busy;
        }
        if name == "setspawn" && p >= 0 {
            // точка появления сервера — она же лобби
            let mut st = self.st.lock().unwrap();
            if let Some(n) = s.player_pos(p).filter(|_| st.cfg.enabled) {
                st.cfg.lobby = Some([n.x, n.y, n.z]);
                if let Err(e) = save(&st.cfg) {
                    s.log(&format!("настройки не сохранились: {e}"));
                }
            }
            return true;
        }
        if name != "cham" {
            return false;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        let mut st = self.st.lock().unwrap();
        let admin = p < 0 || s.has_perm(p, ADMIN); // p < 0 — консоль
        let sub = a.first().copied().unwrap_or("");
        if st.cfg.enabled && p >= 0 && matches!(sub, "play" | "leave" | "menu") {
            drop(st);
            self.choose(s, p, match sub {
                "play" => a.get(1).copied().unwrap_or(""),
                s => s,
            });
            return true;
        }
        if sub.is_empty() || !admin {
            let msg = if !st.cfg.enabled { "§7«Хамелеон» на этом сервере выключен".to_string() } else { st.status() };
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
                    for q in s.players() {
                        acts.extend(st.hello(q));
                    }
                } else {
                    acts.extend(st.stop_all());
                }
                format!("§aРежим {}", if sub == "on" { "включён" } else { "выключен" })
            }
            "reload" => match load() {
                Ok(c) => {
                    let (was, now) = (st.cfg.enabled, c.enabled);
                    st.cfg = c;
                    if was && !now {
                        acts.extend(st.stop_all());
                    } else if !was && now {
                        for q in s.players() {
                            acts.extend(st.hello(q));
                        }
                    }
                    "§aНастройки перечитаны".into()
                }
                Err(e) => format!("§c{e}"),
            },
            _ if !st.cfg.enabled && sub != "info" => "§cРежим выключен: /cham on".into(),
            "maps" => {
                let l: Vec<String> = st.cfg.maps.iter().map(|m| format!("{}{} §7— {} (на {})", if m.on { "§a" } else { "§8" }, m.id, m.name, m.rooms.keys().cloned().collect::<Vec<_>>().join(", "))).collect();
                if l.is_empty() { "§7Карт нет, играют на деревнях".into() } else { format!("§6Карты§7 (зелёные — играют):\n{}", l.join("\n")) }
            }
            "map" => {
                let on = a.get(2).copied();
                match st.cfg.maps.iter_mut().find(|m| Some(m.id.as_str()) == a.get(1).copied()).filter(|_| matches!(on, Some("on" | "off"))) {
                    Some(m) => {
                        m.on = on == Some("on");
                        changed = true;
                        format!("§aКарта «{}» {}", m.name, if m.on { "включена" } else { "выключена: раунд доиграют, новых на ней не будет" })
                    }
                    None => "§c/cham map <id> on|off — список: /cham maps".into(),
                }
            }
            // посмотреть карту или достроить её
            "go" => match st.cfg.maps.iter().find(|m| Some(m.id.as_str()) == a.get(1).copied()).and_then(|m| m.rooms.get(a.get(2).copied().unwrap_or("16")).or_else(|| m.rooms.values().last()).cloned().map(|r| (m.name.clone(), r))) {
                _ if p < 0 => "§cТолько в игре".into(),
                _ if st.member.contains_key(&p) => "§cСначала выйди из режима: /cham leave".into(),
                Some((name, Points { world, center: Some(c), .. })) => {
                    acts.push(Act::Gm(p, 1));
                    acts.push(Act::Go(p, world, c));
                    format!("§aКарта «{name}». §7Обратно — /spawn")
                }
                _ => "§c/cham go <id> [4|8|16] — список: /cham maps".into(),
            },
            // /cham start|stop [4|8|16]; без числа — мой режим, из консоли — все
            "start" | "stop" => {
                let one = a.get(1).and_then(|m| MODES.iter().position(|x| x.id == *m)).or_else(|| st.member.get(&p).copied());
                let mut done = Vec::new();
                for i in 0..3 {
                    if one.is_some_and(|o| o != i) {
                        continue;
                    }
                    let ok = if sub == "stop" {
                        !matches!(st.rooms[i].phase, Phase::Waiting(None))
                    } else {
                        !st.rooms[i].running() && !st.busy(i) && st.members(i).len() >= 2
                    };
                    if ok {
                        acts.extend(st.with(i, |g, c, who| if sub == "stop" { g.stop(c, who) } else { g.start(c, who) }));
                        done.push(MODES[i].id);
                    }
                }
                if done.is_empty() { "§7Нечего".into() } else { format!("§a{}: режимы {}", if sub == "stop" { "Остановлено" } else { "Старт" }, done.join(", ")) }
            }
            "setlobby" | "sethunters" | "setcenter" | "addspawn" => match here {
                None => "§cНе знаю, где ты".into(),
                Some(h) => {
                    changed = true;
                    match sub {
                        "setlobby" => {
                            st.cfg.lobby = Some(h);
                            sethub(s, &st.cfg);
                        }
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
                // /cham village [x z [зерно [4|8|16]]] — деревня 200×200 с центром в точке (по умолчанию — где стоишь); из консоли — с x z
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
                        // четвёртым — для какого режима: 4 и 8 — только середина деревни
                        let mode = a.get(4).and_then(|m| MODES.iter().position(|x| x.id == *m)).unwrap_or(BIG);
                        let mut plan = village::generate(seed);
                        if mode != BIG {
                            village::crop(&mut plan, MODES[mode].half);
                        }
                        let (ox, oz) = (cx - village::W / 2, cz - village::D / 2);
                        st.build = Some(Build { plan, world: w, ox, oy: ground, oz, cursor: 0, changed: 0, by: p, mode });
                        format!("§aСтрою деревню 200×200 вокруг {cx} {cz} (земля y={ground}), по частям — займёт около минуты. Сообщу, когда готово.")
                    }
                }
            }
            "build" => match pos {
                None => "§cНе знаю, где ты".into(),
                Some(q) => {
                    // строитель — в центре арены; строим без замка модуля (тысячи блоков — тики не ждут)
                    let (x, y, z) = (q.x.floor() as i32 - ARENA / 2, q.y.floor() as i32 - 1, q.z.floor() as i32 - ARENA / 2);
                    let seed = st.rooms[0].rnd();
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
            _ => "§7/cham [start|stop|on|off|maps|map|go|build|setlobby|sethunters|setcenter|addspawn|clearspawns|set …|info|reload]".into(),
        };
        let saved = if changed { save(&st.cfg).err() } else { None };
        if matches!(sub, "on" | "off" | "reload") {
            always_day(s, st.cfg.enabled);
            s.claim_hits(st.cfg.enabled);
            for q in s.players() {
                arena(s, q, st.cfg.enabled);
                if !st.cfg.enabled {
                    s.send_plugin(q, "MC189|Round", b"{\"state\":\"\"}");
                }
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

impl St {
    fn stop_all(&mut self) -> Vec<Act> {
        let mut a = Vec::new();
        for i in 0..3 {
            if !self.members(i).is_empty() {
                a.extend(self.with(i, |g, c, who| g.stop(c, who)));
            }
        }
        self.member.clear();
        a
    }

    fn status(&self) -> String {
        let t: Vec<String> = (0..3).map(|i| format!("§e{}§7: {} — {}", MODES[i].name, igrokov(self.members(i).len()), self.rooms[i].status())).collect();
        format!("§6Хамелеон\n{}", t.join("\n"))
    }
}

impl Chameleon {
    /// Выбор в меню или командой: режим ("4", "8", "16"), "leave" — в лобби, "menu" — показать меню.
    fn choose(&self, s: &Server, p: i32, id: &str) {
        let mut st = self.st.lock().unwrap();
        if !st.cfg.enabled {
            return;
        }
        let acts = match (id, MODES.iter().position(|m| m.id == id)) {
            (_, Some(i)) => st.enter(p, &s.player_name(p).unwrap_or_default(), i),
            ("leave", _) => st.leave(p, true),
            _ => {
                s.send_plugin(p, "MC189|Modes", &st.menu(p));
                return;
            }
        };
        drop(st);
        run(s, acts);
    }

    /// Охота: рамки прячущихся для пуль, расплата за промахи, осечки.
    fn hunt_tick(s: &Server, st: &mut St) -> Vec<Act> {
        let mut a = Vec::new();
        let cfg = st.cfg.clone();
        // кто сейчас в раунде и кто из охотников уже охотится (по всем режимам)
        let mut roles: HashMap<i32, Role> = HashMap::new();
        let mut hunting: HashSet<i32> = HashSet::new();
        for g in st.rooms.iter().filter(|g| g.running()) {
            for (&p, &r) in &g.roles {
                roles.insert(p, r);
                if r == Role::Hunter && matches!(g.phase, Phase::Hunt(_)) {
                    hunting.insert(p);
                }
            }
        }
        st.hits.retain(|p, _| roles.contains_key(p));
        st.missed.retain(|p, _| roles.contains_key(p));
        st.jam.retain(|p, _| roles.contains_key(p));
        st.unarmed.retain(|p, _| hunting.contains(p));
        // осечка: автомат, спрятанный во вторую руку, тоже не стреляет
        for &p in st.jam.keys() {
            for slot in 0..45 {
                if s.get_slot(p, slot).is_some_and(|i| i.id == GUN) {
                    s.set_slot(p, slot, Some(GUN), Item::EMPTY);
                }
            }
        }
        st.health.retain(|p, _| roles.contains_key(p));
        if roles.is_empty() {
            return a;
        }
        let now = st.ticks;
        if now % 2 == 0 {
            for (&p, r) in &roles {
                if *r != Role::Hider {
                    continue;
                }
                let Some(pos) = s.player_pos(p) else { continue };
                let q = poses().lock().unwrap().get(&p).map_or(Pose { yaw: pos.yaw, ..Pose::default() }, |x| x.1);
                s.set_hitbox(p, &hitbox(cfg.scale() as f64, q.pose, q.yaw, q.front));
            }
        }
        // патроны у охотника не кончаются
        if now % 40 == 0 {
            for &p in &hunting {
                // автомат пропал — дать новый (две проверки подряд: он мог быть в руке мыши)
                if !st.jam.contains_key(&p) && !(0..45).any(|k| s.get_slot(p, k).is_some_and(|i| i.id == GUN)) {
                    let n = st.unarmed.entry(p).or_default();
                    *n += 1;
                    if *n >= 2 {
                        st.unarmed.remove(&p);
                        a.push(Act::Arm(p));
                    }
                } else {
                    st.unarmed.remove(&p);
                }
                if s.get_slot(p, AMMO_SLOT).is_some_and(|i| i.is_empty() || (i.id == AMMO && i.count < 64)) {
                    s.set_slot(p, AMMO_SLOT, None, Item::new(AMMO, 64, 0));
                }
            }
        }
        for (p, n) in std::mem::take(&mut st.missed) {
            if cfg.miss == 0 || !hunting.contains(&p) || st.jam.contains_key(&p) {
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
            a.push(Act::To(p, note("bad", "Осечка!", format!("Слишком много мимо — автомат вернётся через {} с.", JAM / 20))));
        }
        let back: Vec<i32> = st.jam.iter().filter(|(_, t)| now >= **t).map(|(p, _)| *p).collect();
        for p in back {
            st.jam.remove(&p);
            if hunting.contains(&p) {
                a.push(Act::Arm(p));
                a.push(Act::To(p, note("good", "Автомат снова в порядке", "")));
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
        let spawns: Vec<[f64; 3]> = b.plan.spawns.iter().map(|p| w(*p)).collect();
        if b.mode != BIG {
            let n = spawns.len();
            let pts = Points { world: b.world, center: Some(w(b.plan.center)), hunters_room: Some(w(b.plan.hunters)), spawns };
            let msg = format!("§aКарта «{}» готова (блоков поставлено {}), точек прячущихся {n}.", MODES[b.mode].name, b.changed);
            st.cfg.arenas.insert(MODES[b.mode].id.to_string(), pts);
            return Some(msg);
        }
        st.cfg.center = Some(w(b.plan.center));
        st.cfg.hunters_room = Some(w(b.plan.hunters));
        st.cfg.lobby = Some(w(b.plan.lobby));
        st.cfg.spawns = spawns;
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
        assert!(won.iter().any(|a| matches!(a, Act::All(t) if t.has("Прячущиеся победили"))));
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
        assert!(a.iter().any(|a| matches!(a, Act::All(t) if t.has("Охотники победили"))));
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
        assert!(a.iter().any(|a| matches!(a, Act::All(t) if t.has("Прячущиеся победили"))));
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
        assert!(a.iter().any(|a| matches!(a, Act::All(t) if t.has("выбыл"))));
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

    fn state(n: i32) -> St {
        let c = Chameleon::default();
        let mut st = c.st.into_inner().unwrap();
        st.cfg = cfg();
        for p in 1..=n {
            st.hello(p);
        }
        st
    }

    #[test]
    fn modes_have_their_own_queues() {
        let mut st = state(6);
        for p in 1..=3 {
            st.enter(p, &format!("p{p}"), 0);
        }
        for p in 4..=6 {
            st.enter(p, &format!("p{p}"), 1);
        }
        let mut notes = Vec::new();
        for _ in 0..4 {
            for i in 0..3 {
                notes.extend(st.with(i, |g, c, who| g.second(c, who)));
            }
        }
        // на 4 — началось и касается только своих; на 8 — мало игроков
        assert!(st.rooms[0].running() && !st.rooms[1].running());
        assert!(notes.iter().any(|a| matches!(a, Act::To(p, t) if *p <= 3 && t.title == "Раунд начался")));
        assert!(!notes.iter().any(|a| matches!(a, Act::To(p, _) if *p > 3)) && !notes.iter().any(|a| matches!(a, Act::All(_))));
        // карта общая — режим на 8 ждёт
        assert!(st.busy(1) && !st.busy(0));
        st.cfg.arenas.insert("4".into(), Points { center: Some([500.0, 5.0, 0.0]), ..Points::default() });
        assert!(!st.busy(1) && st.cfg.room(0).center == Some([500.0, 5.0, 0.0]) && st.cfg.room(1).center == cfg().center);
        // ушёл посреди раунда: своё вернули, в лобби
        let hider = *st.rooms[0].roles.iter().find(|(_, r)| **r == Role::Hider).unwrap().0;
        let a = st.leave(hider, true);
        assert!(a.contains(&Act::Skin(hider, false)) && a.contains(&Act::Tp(hider, cfg().lobby.unwrap())) && st.room(hider).is_none());
        let m: serde_json::Value = serde_json::from_slice(&st.menu(if hider == 1 { 2 } else { 1 })).unwrap(); // кто остался
        assert!(m["modes"].as_array().unwrap().len() == 4 && m["modes"][0]["badge_text"] == "Ты здесь" && m["modes"][1]["online"] == 3);
    }

    #[test]
    fn maps_in_their_own_worlds() {
        let mut st = state(6);
        let pts = |w: u32| Points { world: w, center: Some([w as f64, 70.0, 0.0]), hunters_room: Some([w as f64, 36.0, 0.0]), spawns: vec![[w as f64, 70.0, 9.0]] };
        let map = |id: &str, w: u32| Map { id: id.into(), name: id.to_uppercase(), on: true, rooms: [("4".to_string(), pts(w)), ("8".to_string(), pts(w + 1))].into() };
        st.cfg.maps = vec![map("a", 12), map("b", 15)];
        for p in 1..=3 {
            st.enter(p, &format!("p{p}"), 0);
        }
        let mut seen = Vec::new();
        for _ in 0..3 {
            let w = st.setup(0).world;
            let a = st.with(0, |g, c, who| g.start(c, who));
            // все на карте, в её мире; название — в оповещении
            assert_eq!(a.iter().filter(|x| matches!(x, Act::Go(_, q, _) if *q == w)).count(), 3);
            assert!(!a.iter().any(|x| matches!(x, Act::Tp(..))));
            assert!(a.iter().any(|x| matches!(x, Act::To(_, n) if n.title == format!("Карта: {}", st.setup(0).map))));
            // у режима на 8 своя копия — не мешают друг другу; на 16 карт нет — деревня
            st.ready(1);
            st.ready(2);
            assert!(!st.busy(1) && !st.busy(2) && st.setup(2).world == 0 && st.setup(2).center == cfg().center);
            // выключили посреди раунда — доигрывают здесь же
            let id = st.pick[0].clone();
            let other = st.cfg.maps.iter().position(|m| Some(&m.id) == id.as_ref()).unwrap();
            st.cfg.maps[other].on = false;
            assert_eq!(st.setup(0).world, w);
            st.cfg.maps[other].on = true;
            let a = st.with(0, |g, c, who| g.stop(c, who));
            assert!(a.contains(&Act::Tp(1, cfg().lobby.unwrap()))); // лобби — в обычном мире
            seen.push(w);
        }
        assert!(seen[0] != seen[1] && seen[1] != seen[2]); // две карты — по очереди
        // выключили все — снова деревни
        st.cfg.maps.iter_mut().for_each(|m| m.on = false);
        st.ready(0);
        assert!(st.pick[0].is_none() && st.setup(0).world == 0);
        // прежние настройки без карт читаются
        let c: Cfg = serde_json::from_str(r#"{"enabled":true,"arenas":{"4":{"center":[1,2,3]}}}"#).unwrap();
        assert!(c.maps.is_empty() && c.arenas["4"].world == 0);
    }

    #[test]
    fn mode_sizes() {
        let c = cfg();
        for (i, hunters) in [(0, 1), (1, 2), (2, 4)] {
            let r = c.room(i);
            assert_eq!(Game::hunters_for(r.max_players, r.hunters_per), hunters);
        }
        let mut st = state(6);
        for p in 1..=5 {
            st.enter(p, &format!("p{p}"), 0);
        }
        assert_eq!(st.members(0).len(), 4, "пятый не помещается");
    }

    #[test]
    fn hunter_is_immortal_until_the_end() {
        let c = cfg();
        let (mut g, ps) = game(3);
        let a = g.start(&c, &ps);
        let hunter = *g.roles.iter().find(|(_, r)| **r == Role::Hunter).unwrap().0;
        assert!(a.contains(&Act::Immortal(hunter, true)) && !ps.iter().any(|p| *p != hunter && a.contains(&Act::Immortal(*p, true))));
        assert!(g.stop(&c, &ps).contains(&Act::Immortal(hunter, false)));
    }
}
