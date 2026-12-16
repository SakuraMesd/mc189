//! Навыки (этап 4, docs/SKILLS.md): 13 навыков, уровни 1–99 по кривой RuneScape, опыт от дела, бонусы за уровни,
//! окно "skills" (docs/UI-V1.md), команды /skills, защита от фарма — позиции поставленных игроками блоков (placed.bin).
//!
//! Опыт — целое u64 в профиле игрока (`"skills": {"mining": 1234}`), посещённые точки навигации — `"visited": [...]`.
//! Пока игрок онлайн, опыт живёт в Player (skills::Data); сохраняется вместе с профилем.
use crate::proto::*;
use crate::{send, Conn, Shared};
use serde_json::{json, Value};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

pub const MAX_LEVEL: u32 = 99;
/// Строка опыта над хотбаром — не чаще раза в 0.5 с на навык.
const BAR_EVERY: Duration = Duration::from_millis(500);
/// Спешка «бесконечная» (32767 тиков — у клиента «**:**»); заново раз в 20 минут, пока не кончилась.
const HASTE_TICKS: i32 = 32767;
const HASTE_REFRESH: Duration = Duration::from_secs(20 * 60);

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Branch {
    Combat,
    Piloting,
    Gathering,
    Crafts,
}

impl Branch {
    pub fn title(self) -> &'static str {
        match self {
            Branch::Combat => "Боевые",
            Branch::Piloting => "Пилотирование",
            Branch::Gathering => "Добыча",
            Branch::Crafts => "Ремёсла",
        }
    }
    /// id вкладки окна
    pub fn tab(self) -> &'static str {
        match self {
            Branch::Combat => "combat",
            Branch::Piloting => "pilot",
            Branch::Gathering => "gather",
            Branch::Crafts => "craft",
        }
    }
}

pub struct Skill {
    pub id: &'static str,
    pub name: &'static str,
    pub branch: Branch,
    /// есть ли уже откуда брать опыт
    pub live: bool,
    /// «Откуда опыт» (окно)
    pub source: &'static str,
    /// короткое описание (окно)
    pub desc: &'static str,
}

pub const SKILLS: [Skill; 13] = [
    Skill { id: "melee", name: "Ближний бой", branch: Branch::Combat, live: false, source: "Появится вместе с боем", desc: "Удары оружием ближнего боя." },
    Skill { id: "endurance", name: "Выносливость", branch: Branch::Combat, live: true, source: "Пережитый урон: 4 опыта за единицу (до 200 в минуту)", desc: "Чем больше переживёшь, тем крепче станешь: больше здоровья." },
    Skill { id: "plasma", name: "Плазменное оружие", branch: Branch::Combat, live: false, source: "Появится вместе с боем", desc: "Стрельба из плазменного оружия." },
    Skill { id: "piloting", name: "Пилотирование", branch: Branch::Piloting, live: true, source: "Полёт пилотом: 1 опыт за 40 блоков (до 600 в минуту)", desc: "Корабль слушается лучше: выше скорость, форсаж и поворот." },
    Skill { id: "ship_weapons", name: "Корабельное оружие", branch: Branch::Piloting, live: false, source: "Появится вместе с боем", desc: "Орудия кораблей." },
    Skill { id: "navigation", name: "Навигация", branch: Branch::Piloting, live: true, source: "Мини-варп: 40 опыта; первое посещение точки навигации: 250", desc: "Варп заряжается и перезаряжается быстрее." },
    Skill { id: "mining", name: "Шахтёрство", branch: Branch::Gathering, live: true, source: "Ломание в выживании непоставленных блоков: земля, камень, руды", desc: "Руды дают больше, а кирка работает быстрее." },
    Skill { id: "gathering", name: "Сбор растений", branch: Branch::Gathering, live: true, source: "Брёвна, листва, цветы, грибы, урожай (только не поставленные игроками)", desc: "Растения иногда дают двойную добычу." },
    Skill { id: "hunting", name: "Охота", branch: Branch::Gathering, live: false, source: "Появится вместе с боем", desc: "Охота на существ." },
    Skill { id: "engineering", name: "Инженерия", branch: Branch::Crafts, live: true, source: "Ремонт инструментов на станции ремонта: опыт за восстановленную прочность (от 5 за ремонт)", desc: "Детали, модули кораблей и ремонт техники." },
    Skill { id: "gunsmith", name: "Оружейник", branch: Branch::Crafts, live: false, source: "Появится вместе с ремеслом", desc: "Изготовление оружия." },
    Skill { id: "cooking", name: "Кулинария", branch: Branch::Crafts, live: false, source: "Появится вместе с ремеслом", desc: "Еда и напитки." },
    Skill { id: "chemistry", name: "Химия", branch: Branch::Crafts, live: false, source: "Появится вместе с ремеслом", desc: "Топливо, зелья и составы." },
];

pub fn skill(id: &str) -> Option<&'static Skill> {
    SKILLS.iter().find(|s| s.id == id)
}

/// Навык по вводу игрока: id, название (без регистра) или начало названия.
pub fn find_skill(q: &str) -> Option<&'static Skill> {
    let q = q.to_lowercase();
    SKILLS
        .iter()
        .find(|s| s.id == q || s.name.to_lowercase() == q)
        .or_else(|| SKILLS.iter().find(|s| s.id.starts_with(&q) || s.name.to_lowercase().starts_with(&q)))
}

// ---------- кривая опыта ----------

/// Опыт до уровня L (индекс — уровень, 0 и 1 — 0).
fn table() -> &'static [u64; 101] {
    static T: OnceLock<[u64; 101]> = OnceLock::new();
    T.get_or_init(|| {
        let mut t = [0u64; 101];
        let mut sum = 0u64;
        for l in 1..100u32 {
            sum += (l as f64 + 300.0 * 2f64.powf(l as f64 / 7.0)).floor() as u64;
            t[l as usize + 1] = sum / 4;
        }
        t[100] = u64::MAX;
        t
    })
}

/// Опыт, нужный для уровня l (1..=99).
pub fn xp_for(l: u32) -> u64 {
    table()[l.clamp(1, MAX_LEVEL) as usize]
}

pub fn level(xp: u64) -> u32 {
    (1..=MAX_LEVEL).rev().find(|&l| xp_for(l) <= xp).unwrap_or(1)
}

/// Доля пути до следующего уровня, 0..100 (на 99 — 100).
pub fn progress(xp: u64) -> u32 {
    let l = level(xp);
    if l >= MAX_LEVEL {
        return 100;
    }
    let (a, b) = (xp_for(l), xp_for(l + 1));
    (((xp - a) as f64 / (b - a) as f64) * 100.0).floor() as u32
}

// ---------- бонусы ----------

/// Скорость и форсаж корабля: +0.25 % за уровень пилотирования.
pub fn speed_mult(piloting: u32) -> f64 {
    1.0 + 0.0025 * piloting.saturating_sub(1) as f64 // 1-й уровень — база (30/50 как у таблицы)
}
/// Поворот: +0.2 % за уровень.
pub fn turn_mult(piloting: u32) -> f64 {
    1.0 + 0.002 * piloting.saturating_sub(1) as f64
}
/// Зарядка варпа: −0.2 % за уровень навигации.
pub fn warp_charge_mult(nav: u32) -> f64 {
    1.0 - 0.002 * nav.saturating_sub(1) as f64
}
/// Перезарядка варпа: −0.4 % за уровень.
pub fn warp_cooldown_mult(nav: u32) -> f64 {
    1.0 - 0.004 * nav.saturating_sub(1) as f64
}
/// Шанс двойной добычи (шахтёрство — из руд, сбор — растения): уровень × 0.5 %.
pub fn double_chance(l: u32) -> f64 {
    l.saturating_sub(1) as f64 * 0.005
}
/// Спешка по шахтёрству: 0 — нет, 1 — I (с 40), 2 — II (с 80).
pub fn haste(mining: u32) -> u8 {
    match mining {
        80.. => 2,
        40.. => 1,
        _ => 0,
    }
}
/// Максимум здоровья по выносливости: +2 на 25, 50, 75, 99 (до 28).
pub fn max_health(endurance: u32) -> f32 {
    20.0 + 2.0 * [25, 50, 75, 99].iter().filter(|&&l| endurance >= l).count() as f32
}

// ---------- опыт за блоки ----------

/// Свои блоки (loader/res/mc189_blocks.txt): руда / метеорит / растение.
fn custom_xp() -> &'static HashMap<u16, (&'static str, u32)> {
    static T: OnceLock<HashMap<u16, (&'static str, u32)>> = OnceLock::new();
    T.get_or_init(|| {
        let mut m = HashMap::new();
        for line in include_str!("../../loader/res/mc189_blocks.txt").lines() {
            let p: Vec<&str> = line.trim().split(';').collect();
            let Some(id) = p.first().and_then(|s| s.parse::<u16>().ok()) else { continue };
            let (name, title) = (p.get(1).copied().unwrap_or(""), p.get(2).copied().unwrap_or("").to_lowercase());
            let kind = p.get(5).copied().unwrap_or("cube");
            // руды и растения планет v2 (docs/PLANETS-V2.md §3): обычные 20, средние 35, редкие 60, ядро ИИ 120
            let v2 = match name {
                "mc189_iron_ore" | "mc189_copper_ore" | "mc189_flint_ore" | "mc189_nickel_ore" | "mc189_ai_scrap" => Some(("mining", 20)),
                "mc189_titanium_ore" | "mc189_cobalt_ore" | "mc189_silver_ore" | "mc189_tungsten_ore" | "mc189_cryo_ice" | "mc189_obsidian_shale" => Some(("mining", 35)),
                "mc189_uranium_ore" | "mc189_platinum_ore" | "mc189_rare_earth_ore" | "mc189_solar_quartz_ore" | "mc189_plasma_crystal_ore" | "mc189_nanochip_node" => Some(("mining", 60)),
                "mc189_ai_core" => Some(("mining", 120)),
                "mc189_biomass" => Some(("gathering", 4)),
                "mc189_healing_herb" | "mc189_toxic_mushroom" => Some(("gathering", 6)),
                _ => None,
            };
            if let Some(e) = v2 {
                m.insert(id, e);
            } else if name.contains("meteorite") {
                m.insert(id, ("mining", 60));
            } else if name.contains("ore") || title.contains("руда") {
                m.insert(id, ("mining", 40));
            } else if kind == "plant" || kind == "tall" {
                m.insert(id, ("gathering", 3));
            }
        }
        m
    })
}

/// Навык и опыт за ломание блока (state = id << 4 | meta). None — опыта нет.
pub fn block_xp(state: u16) -> Option<(&'static str, u32)> {
    let (id, meta) = (state >> 4, state & 15);
    let m = |x| Some(("mining", x));
    let g = |x| Some(("gathering", x));
    match id {
        2 | 3 | 12 | 13 | 82 | 78 | 80 | 60 | 110 => m(1),
        1 | 4 | 24 | 179 | 87 | 48 => m(2),
        16 => m(8),
        15 => m(15),
        14 => m(25),
        73 | 74 => m(12),
        21 => m(18),
        153 => m(12),
        56 => m(60),
        129 => m(80),
        49 => m(20),
        89 => m(10),
        17 | 162 => g(6),
        18 | 161 => g(1),
        37 | 38 | 31 | 32 | 6 | 175 => g(2),
        86 | 103 => g(5),
        39 | 40 => g(3),
        83 | 81 => g(2),
        // урожай — только созревший
        59 | 141 | 142 if meta >= 7 => g(4),
        _ => custom_xp().get(&id).copied(),
    }
}

/// Руда (двойная добыча шахтёрства — только из руд, не из камня/земли).
pub fn is_ore(state: u16) -> bool {
    let id = state >> 4;
    matches!(id, 14 | 15 | 16 | 21 | 56 | 73 | 74 | 129 | 153) || custom_xp().get(&id).is_some_and(|e| e.0 == "mining")
}

// ---------- поставленные игроками блоки (защита от фарма) ----------

/// Множество позиций поставленных игроками блоков по мирам, файл <папка мира>/placed.bin (i32 x, y, z LE подряд).
pub struct Placed {
    worlds: Vec<(PathBuf, HashSet<(i32, i32, i32)>, bool)>,
}

impl Placed {
    pub fn load(dirs: Vec<PathBuf>) -> Self {
        let worlds = dirs
            .into_iter()
            .map(|d| {
                let path = d.join("placed.bin");
                let mut set = HashSet::new();
                match std::fs::read(&path) {
                    Err(e) if e.kind() != std::io::ErrorKind::NotFound => {
                        // не затирать: копия рядом, работаем с пустым множеством
                        let _ = std::fs::copy(&path, path.with_extension("bin.bad"));
                        println!("ВНИМАНИЕ: {} не прочитан ({e}) — копия .bin.bad", path.display());
                    }
                    _ => {}
                }
                if let Ok(b) = std::fs::read(&path) {
                    for c in b.chunks_exact(12) {
                        let i = |k: usize| i32::from_le_bytes(c[k..k + 4].try_into().unwrap());
                        set.insert((i(0), i(4), i(8)));
                    }
                }
                (path, set, false)
            })
            .collect();
        Placed { worlds }
    }

    pub fn is_placed(&self, wid: usize, x: i32, y: i32, z: i32) -> bool {
        // замкнутый мир планеты: позиции канонические (docs/PLANETS-V3.md B.2)
        let (x, z) = (crate::wrap::canon_i(wid, x), crate::wrap::canon_i(wid, z));
        self.worlds.get(wid).is_some_and(|w| w.1.contains(&(x, y, z)))
    }

    /// Все поставленные блоки мира (сверка мест башен при старте).
    pub fn positions(&self, wid: usize) -> Vec<(i32, i32, i32)> {
        self.worlds.get(wid).map_or(Vec::new(), |w| w.1.iter().copied().collect())
    }

    pub fn mark(&mut self, wid: usize, x: i32, y: i32, z: i32) {
        let (x, z) = (crate::wrap::canon_i(wid, x), crate::wrap::canon_i(wid, z));
        if let Some(w) = self.worlds.get_mut(wid) {
            if w.1.insert((x, y, z)) {
                w.2 = true;
            }
        }
    }

    /// Забыть позицию (блок сломан). true — была.
    pub fn forget(&mut self, wid: usize, x: i32, y: i32, z: i32) -> bool {
        let (x, z) = (crate::wrap::canon_i(wid, x), crate::wrap::canon_i(wid, z));
        let Some(w) = self.worlds.get_mut(wid) else { return false };
        let was = w.1.remove(&(x, y, z));
        w.2 |= was;
        was
    }

    /// Изменившиеся миры → (файл, байты); пометка «изменено» снимается. Писать — уже без замка (write_snapshot).
    pub fn snapshot(&mut self) -> Vec<(PathBuf, Vec<u8>)> {
        let mut out = Vec::new();
        for (path, set, dirty) in self.worlds.iter_mut().filter(|w| w.2) {
            let mut b = Vec::with_capacity(set.len() * 12);
            for (x, y, z) in set.iter() {
                b.extend_from_slice(&x.to_le_bytes());
                b.extend_from_slice(&y.to_le_bytes());
                b.extend_from_slice(&z.to_le_bytes());
            }
            *dirty = false;
            out.push((path.clone(), b));
        }
        out
    }

    /// Записать (раз в 30 с и при остановке): снимок под замком, запись — без него.
    pub fn save_shared(m: &std::sync::Mutex<Placed>) {
        let snap = m.lock().unwrap().snapshot();
        for (path, b) in snap {
            let tmp = path.with_extension("tmp");
            if let Err(e) = std::fs::write(&tmp, &b).and_then(|_| std::fs::rename(&tmp, &path)) {
                println!("ВНИМАНИЕ: {} не сохранён: {e}", path.display());
            }
        }
    }

    #[cfg(test)]
    pub fn save(&mut self) {
        for (path, b) in self.snapshot() {
            let tmp = path.with_extension("tmp");
            let _ = std::fs::write(&tmp, &b).and_then(|_| std::fs::rename(&tmp, &path));
        }
    }
}

// ---------- данные игрока ----------

/// Навыки игрока онлайн: опыт и посещённые точки (в профиле) + счётчики (только в памяти).
#[derive(Default)]
pub struct Data {
    pub xp: BTreeMap<String, u64>,
    pub visited: Vec<String>,
    /// строка опыта: навык → (накоплено, когда показана последняя)
    bar: HashMap<&'static str, (u64, Option<Instant>)>,
    /// предел опыта в минуту: навык → (начало минуты, выдано)
    caps: HashMap<&'static str, (Instant, u64)>,
    /// пройденные пилотом блоки, ещё не ставшие опытом
    pilot_acc: f64,
    /// точка отсчёта опыта пилотирования (место, время)
    pilot_sample: Option<([f64; 3], Instant)>,
    /// когда последний раз слали спешку (и какую)
    haste_at: Option<Instant>,
}

impl Data {
    pub fn new(xp: BTreeMap<String, u64>, visited: Vec<String>) -> Self {
        Data { xp, visited, ..Default::default() }
    }
    pub fn level(&self, id: &str) -> u32 {
        level(self.xp.get(id).copied().unwrap_or(0))
    }
    pub fn max_health(&self) -> f32 {
        max_health(self.level("endurance"))
    }
}

/// Предел опыта в минуту у навыка (None — без предела).
fn cap_per_min(id: &str) -> Option<u64> {
    match id {
        "endurance" => Some(200),
        "piloting" => Some(600),
        // запас на честную быструю добычу; дальше — подделанный клиент (ломает без копания)
        "mining" => Some(3000),
        "gathering" => Some(2000),
        "navigation" => Some(1500),
        _ => None,
    }
}

fn action_bar(text: &str) -> Vec<u8> {
    crate::chat_packet(&chat_json(text), 2)
}

fn bar_text(sk: &Skill, gained: u64, xp: u64) -> String {
    format!("§a+{gained} опыта §7· §f{} §7· {} %", sk.name, progress(xp))
}

fn title_pkts(title: &str, sub: &str) -> Vec<Vec<u8>> {
    vec![
        Buf::packet(0x45).varint(2).i32(10).i32(50).i32(10).take(),
        Buf::packet(0x45).varint(1).string(&chat_json(sub)).take(),
        Buf::packet(0x45).varint(0).string(&chat_json(title)).take(),
    ]
}

fn sound_pkt(name: &str, x: f64, y: f64, z: f64) -> Vec<u8> {
    Buf::packet(0x29).string(name).i32((x * 8.0) as i32).i32((y * 8.0) as i32).i32((z * 8.0) as i32).f32(1.0).u8(63).take()
}

/// 0x1D спешка (или 0x1E снять, если уровня мало).
pub fn haste_pkt(eid: i32, h: u8) -> Vec<u8> {
    if h == 0 {
        Buf::packet(0x1E).varint(eid).i8(3).take()
    } else {
        Buf::packet(0x1D).varint(eid).i8(3).i8(h as i8 - 1).varint(HASTE_TICKS).bool(true).take()
    }
}

/// 0x20 generic.maxHealth.
pub fn max_health_pkt(eid: i32, v: f32) -> Vec<u8> {
    Buf::packet(0x20).varint(eid).i32(1).string("generic.maxHealth").f64(v as f64).varint(0).take()
}

impl Shared {
    /// Изменить опыт навыка игрока eid: f(старый) → новый. bar — показать «+N опыта» (выдача за дело).
    /// Новый уровень — заголовок, звук, чат; уровень 99 — всем; бонусы с эффектами — заново.
    pub fn skill_change(&self, eid: i32, id: &str, bar: bool, f: impl FnOnce(u64) -> u64) {
        let Some(sk) = skill(id) else { return };
        let mut everyone = None;
        {
            let mut ps = self.players.lock().unwrap();
            let Some(p) = ps.get_mut(&eid) else { return };
            let old = p.skills.xp.get(sk.id).copied().unwrap_or(0);
            let new = f(old);
            if new == old {
                return;
            }
            if new == 0 {
                p.skills.xp.remove(sk.id);
            } else {
                p.skills.xp.insert(sk.id.to_string(), new);
            }
            let (l0, l1) = (level(old), level(new));
            if bar && new > old {
                let e = p.skills.bar.entry(sk.id).or_insert((0, None));
                e.0 += new - old;
                if e.1.map_or(true, |t| t.elapsed() >= BAR_EVERY) {
                    send(&p.tx, action_bar(&bar_text(sk, e.0, new)));
                    *e = (0, Some(Instant::now()));
                }
            }
            if l1 > l0 {
                for b in title_pkts(&format!("§eУровень {l1}"), sk.name) {
                    send(&p.tx, b);
                }
                send(&p.tx, sound_pkt("random.levelup", p.x, p.y - p.wy as f64, p.z));
                send(&p.tx, crate::chat_packet(&chat_json(&format!("§aНавык «{}»: уровень {l1}", sk.name)), 0));
                if l1 == MAX_LEVEL {
                    everyone = Some(format!("§6{} достиг 99 уровня навыка «{}» — Мастер!", p.name, sk.name));
                }
            }
            if l1 != l0 {
                match sk.id {
                    "mining" if haste(l1) != haste(l0) || haste(l1) > 0 => {
                        if haste(l1) < haste(l0) {
                            send(&p.tx, haste_pkt(eid, 0)); // клиент не понижает силу эффекта — сначала снять
                        }
                        send(&p.tx, haste_pkt(eid, haste(l1)));
                        p.skills.haste_at = (haste(l1) > 0).then(Instant::now);
                    }
                    "endurance" if max_health(l1) != max_health(l0) => {
                        send(&p.tx, max_health_pkt(eid, max_health(l1)));
                    }
                    _ => {}
                }
            }
        }
        if let Some(t) = everyone {
            self.broadcast_chat(&t);
        }
    }

    /// Опыт за дело (с пределом в минуту, если он есть у навыка).
    pub fn add_xp(&self, eid: i32, id: &str, amount: u64) {
        if amount == 0 || self.players.lock().unwrap().get(&eid).is_some_and(|p| p.zone_fx.has(mc189_module_api::zone::NO_XP)) {
            return;
        }
        let amount = match cap_per_min(id) {
            Some(cap) => {
                let mut ps = self.players.lock().unwrap();
                let Some(p) = ps.get_mut(&eid) else { return };
                let Some(sk) = skill(id) else { return };
                let e = p.skills.caps.entry(sk.id).or_insert((Instant::now(), 0));
                if e.0.elapsed() >= Duration::from_secs(60) {
                    *e = (Instant::now(), 0);
                }
                let a = amount.min(cap.saturating_sub(e.1));
                e.1 += a;
                a
            }
            None => amount,
        };
        if amount > 0 {
            self.skill_change(eid, id, true, |x| x.saturating_add(amount));
        }
    }

    /// Принятая поза пилота: 1 опыт за 40 блоков. Считается смещение раз в секунду (а не сумма шагов поз —
    /// качание на месте опыта не даёт), не больше 100 б/с реального времени.
    pub fn pilot_moved(&self, eid: i32, pos: [f64; 3]) {
        if !pos.iter().all(|v| v.is_finite()) {
            return;
        }
        let xp = {
            let mut ps = self.players.lock().unwrap();
            let Some(p) = ps.get_mut(&eid) else { return };
            let dist = match p.skills.pilot_sample {
                Some((s, t)) if t.elapsed() < Duration::from_secs(1) => {
                    let _ = s;
                    return;
                }
                Some((s, t)) if t.elapsed() < Duration::from_secs(5) => {
                    let d = ((pos[0] - s[0]).powi(2) + (pos[1] - s[1]).powi(2) + (pos[2] - s[2]).powi(2)).sqrt();
                    d.min(100.0 * t.elapsed().as_secs_f64())
                }
                _ => 0.0, // посадка или долгий перерыв — только новая точка отсчёта
            };
            p.skills.pilot_sample = Some((pos, Instant::now()));
            p.skills.pilot_acc += dist;
            let xp = (p.skills.pilot_acc / 40.0).floor();
            p.skills.pilot_acc -= xp * 40.0;
            xp as u64
        };
        self.add_xp(eid, "piloting", xp);
    }

    pub fn skill_level(&self, eid: i32, id: &str) -> u32 {
        self.players.lock().unwrap().get(&eid).map_or(1, |p| p.skills.level(id))
    }

    /// Эффекты бонусов игроку (вход, возрождение): максимум здоровья и спешка.
    pub fn skill_effects(&self, eid: i32) {
        let mut ps = self.players.lock().unwrap();
        let Some(p) = ps.get_mut(&eid) else { return };
        send(&p.tx, max_health_pkt(eid, p.skills.max_health()));
        let h = haste(p.skills.level("mining"));
        if h > 0 {
            send(&p.tx, haste_pkt(eid, h));
            p.skills.haste_at = Some(Instant::now());
        }
    }

    /// Окно навыков игрока eid (своих или чужих — по view).
    pub fn skills_json(&self, eid: i32, selected: &str) -> Option<Value> {
        let v = views().lock().unwrap().get(&eid).cloned().unwrap_or_default();
        let (name, xp) = {
            let ps = self.players.lock().unwrap();
            let me = ps.get(&eid)?;
            match &v.target {
                None => (None, me.skills.xp.clone()),
                Some(t) => match ps.values().find(|p| p.name.eq_ignore_ascii_case(t)) {
                    Some(p) => (Some(p.name.clone()), p.skills.xp.clone()),
                    None => (Some(t.clone()), crate::accounts::load_skills(t).map(|s| s.0).unwrap_or_default()),
                },
            }
        };
        Some(window(name.as_deref(), &xp, &v.tab, selected))
    }
}

/// Тикер навыков (4 раза в секунду): накопленные строки опыта; раз в секунду — посещение точек навигации
/// и продление спешки.
pub fn spawn_ticker(sh: Arc<Shared>) {
    tokio::spawn(async move {
        let mut t = tokio::time::interval(Duration::from_millis(250));
        let mut n = 0u64;
        loop {
            t.tick().await;
            n += 1;
            let mut visits: Vec<(i32, String, String)> = Vec::new();
            let points = if n % 4 == 0 { crate::navpoints::points().lock().unwrap().list.clone() } else { Vec::new() };
            // открытие точек — только пилотам: позы корабля сервер проверяет на скорость, а позиции пешего — нет
            // (подделанный клиент «телепортом» собрал бы все точки)
            let pilots: std::collections::HashSet<i32> = if n % 4 == 0 { sh.pilot_eids() } else { Default::default() };
            {
                let mut ps = sh.players.lock().unwrap();
                for (eid, p) in ps.iter_mut() {
                    for (id, e) in p.skills.bar.iter_mut() {
                        if e.0 > 0 && e.1.map_or(true, |t| t.elapsed() >= BAR_EVERY) {
                            let xp = p.skills.xp.get(*id).copied().unwrap_or(0);
                            if let Some(sk) = skill(id) {
                                send(&p.tx, action_bar(&bar_text(sk, e.0, xp)));
                            }
                            *e = (0, Some(Instant::now()));
                        }
                    }
                    if n % 4 != 0 {
                        continue;
                    }
                    if p.skills.haste_at.is_some_and(|t| t.elapsed() >= HASTE_REFRESH) {
                        let h = haste(p.skills.level("mining"));
                        send(&p.tx, haste_pkt(*eid, h));
                        p.skills.haste_at = (h > 0).then(Instant::now);
                    }
                    if p.gamemode == 3 || !pilots.contains(eid) {
                        continue;
                    }
                    for pt in points.iter().filter(|pt| pt.world == p.wid) {
                        if p.skills.visited.contains(&pt.id) {
                            continue;
                        }
                        let (dx, dz) = (crate::wrap::delta(p.wid, p.x, pt.pos[0]), crate::wrap::delta(p.wid, p.z, pt.pos[2]));
                        let d = (dx.powi(2) + (p.y - pt.pos[1]).powi(2) + dz.powi(2)).sqrt();
                        if d < visit_radius(pt.kind, pt.radius) {
                            p.skills.visited.push(pt.id.clone());
                            visits.push((*eid, pt.id.clone(), pt.title.clone()));
                        }
                    }
                }
            }
            for (eid, _id, title) in visits {
                if let Some(p) = sh.players.lock().unwrap().get(&eid) {
                    send(&p.tx, crate::chat_packet(&chat_json(&format!("§bОткрыта точка навигации: {title} (+250 опыта навигации)")), 0));
                }
                sh.add_xp(eid, "navigation", 250);
            }
        }
    });
}

/// Расстояние «посещения» точки: планета/солнце — радиус + 1500, станция/точка — радиус + 300.
/// Сохранённые навыки всех профилей для /skills top — не чаще раза в минуту с диска.
fn cached_all_skills() -> Vec<(String, BTreeMap<String, u64>)> {
    static C: std::sync::OnceLock<Mutex<Option<(Instant, Vec<(String, BTreeMap<String, u64>)>)>>> = std::sync::OnceLock::new();
    let m = C.get_or_init(|| Mutex::new(None));
    let mut g = m.lock().unwrap();
    if let Some((t, v)) = g.as_ref() {
        if t.elapsed() < Duration::from_secs(60) {
            return v.clone();
        }
    }
    let v = crate::accounts::all_skills();
    *g = Some((Instant::now(), v.clone()));
    v
}

pub fn visit_radius(kind: u8, r: f64) -> f64 {
    r + if kind <= 1 { 1500.0 } else { 300.0 }
}

// ---------- окно ----------

#[derive(Clone)]
pub struct View {
    pub tab: String,
    /// чужие навыки (просмотр), None — свои
    pub target: Option<String>,
}

impl Default for View {
    fn default() -> Self {
        View { tab: "all".into(), target: None }
    }
}

fn views() -> &'static Mutex<HashMap<i32, View>> {
    static V: OnceLock<Mutex<HashMap<i32, View>>> = OnceLock::new();
    V.get_or_init(|| Mutex::new(HashMap::new()))
}

pub fn view_set(eid: i32, target: Option<String>) {
    views().lock().unwrap().insert(eid, View { tab: "all".into(), target });
}

pub fn view_tab(eid: i32, tab: &str) {
    views().lock().unwrap().entry(eid).or_default().tab = tab.to_string();
}

pub fn view_forget(eid: i32) {
    views().lock().unwrap().remove(&eid);
}

const TABS: [(&str, &str); 5] = [("all", "Все"), ("combat", "Боевые"), ("pilot", "Пилотирование"), ("gather", "Добыча"), ("craft", "Ремёсла")];

/// Бонусы навыка на уровне l: (открытые, следующий с уровнем).
pub fn bonuses(id: &str, l: u32) -> (Vec<(String, String)>, Option<(u32, String, String)>) {
    let mut open = Vec::new();
    let mut next = None;
    match id {
        "mining" => {
            open.push(("Двойная добыча из руд".to_string(), format!("{:.1} %", double_chance(l) * 100.0)));
            if l >= 40 {
                open.push(("Спешка".into(), if l >= 80 { "II".into() } else { "I".into() }));
            }
            if l < 40 {
                next = Some((40, "Спешка".into(), "I".into()));
            } else if l < 80 {
                next = Some((80, "Спешка".into(), "II".into()));
            }
        }
        "gathering" => open.push(("Двойная добыча".into(), format!("{:.1} %", double_chance(l) * 100.0))),
        "piloting" => {
            open.push(("Скорость и форсаж".into(), format!("+{:.2} %", (speed_mult(l) - 1.0) * 100.0)));
            open.push(("Поворот".into(), format!("+{:.1} %", (turn_mult(l) - 1.0) * 100.0)));
        }
        "navigation" => {
            open.push(("Зарядка варпа".into(), format!("−{:.1} %", (1.0 - warp_charge_mult(l)) * 100.0)));
            open.push(("Перезарядка варпа".into(), format!("−{:.1} %", (1.0 - warp_cooldown_mult(l)) * 100.0)));
        }
        "endurance" => {
            let h = max_health(l);
            if h > 20.0 {
                open.push(("Здоровье".into(), format!("+{:.0} (макс. {:.0})", h - 20.0, h)));
            }
            if let Some(&n) = [25u32, 50, 75, 99].iter().find(|&&n| l < n) {
                next = Some((n, "Здоровье".into(), "+2".into()));
            }
        }
        _ => {}
    }
    (open, next)
}

fn branch_of_tab(tab: &str) -> Option<Branch> {
    [Branch::Combat, Branch::Piloting, Branch::Gathering, Branch::Crafts].into_iter().find(|b| b.tab() == tab)
}

/// JSON окна "skills" (docs/SKILLS.md §5). who — чужой ник (просмотр) или None.
pub fn window(who: Option<&str>, xp: &BTreeMap<String, u64>, tab: &str, selected: &str) -> Value {
    let tab = if TABS.iter().any(|t| t.0 == tab) { tab } else { "all" };
    let get = |id: &str| xp.get(id).copied().unwrap_or(0);
    let total_lvl: u32 = SKILLS.iter().map(|s| level(get(s.id))).sum();
    let total_xp: u64 = SKILLS.iter().map(|s| get(s.id)).sum();
    let list: Vec<&Skill> = SKILLS.iter().filter(|s| branch_of_tab(tab).map_or(true, |b| s.branch == b)).collect();
    let items: Vec<Value> = list
        .iter()
        .map(|s| {
            let (x, l) = (get(s.id), level(get(s.id)));
            let sub = if !s.live && x == 0 { "Скоро".to_string() } else if l >= MAX_LEVEL { format!("Уровень {l} · Мастер") } else { format!("Уровень {l} · {} %", progress(x)) };
            json!({"key": s.id, "icon": "skill", "title": s.name, "sub": sub, "right": l.to_string(),
                   "color": if l >= MAX_LEVEL { "#FFD060" } else if s.live { "#9FB4FF" } else { "#808080" }, "dim": !s.live})
        })
        .collect();
    let sel = list.iter().find(|s| s.id == selected).or(list.first()).copied();
    let mut v = json!({
        "id": "skills", "type": "list",
        "title": match who { Some(n) => format!("НАВЫКИ: {n}"), None => "НАВЫКИ".into() },
        "subtitle": format!("Общий уровень {total_lvl} · опыт {total_xp}"),
        "tabs": TABS.iter().map(|(id, label)| json!({"id": id, "label": label, "active": *id == tab})).collect::<Vec<_>>(),
        "items": items,
        "selected": sel.map_or("", |s| s.id),
        "empty": "Навыков нет",
        "buttons": [{"id": "close", "label": "Закрыть", "style": "normal", "enabled": true}],
        "hint": "K — навыки · Tab — ветка · Esc — закрыть",
    });
    if let Some(s) = sel {
        let x = get(s.id);
        let l = level(x);
        let mut rows = vec![json!(["Уровень", format!("{l} из {MAX_LEVEL}")]), json!(["Опыт", x.to_string()])];
        rows.push(json!(["До следующего", if l >= MAX_LEVEL { "—".to_string() } else { (xp_for(l + 1) - x).to_string() }]));
        rows.push(json!(["Откуда опыт", s.source]));
        let bars = if l >= MAX_LEVEL {
            vec![json!({"label": "Максимальный уровень", "value": 1, "max": 1, "color": "#FFD060"})]
        } else {
            vec![json!({"label": format!("До уровня {}", l + 1), "value": x - xp_for(l), "max": xp_for(l + 1) - xp_for(l), "color": "#48A8E8"})]
        };
        let (open, next) = bonuses(s.id, l);
        let mut slots: Vec<Value> = open.into_iter().map(|(a, b)| json!({"label": a, "value": b, "dim": false})).collect();
        if let Some((n, a, b)) = next {
            slots.push(json!({"label": format!("на {n} ур.: {a}"), "value": b, "dim": true}));
        }
        if slots.is_empty() {
            let what = if s.branch == Branch::Crafts { "ремеслом" } else { "боем" };
            slots.push(json!({"label": "Бонусы", "value": format!("появятся вместе с {what}"), "dim": true}));
        }
        if l >= MAX_LEVEL {
            slots.push(json!({"label": "Титул", "value": format!("Мастер: {}", s.name), "dim": false}));
        }
        v["detail"] = json!({"title": s.name, "subtitle": s.branch.title(), "rows": rows, "bars": bars, "slots_title": "Бонусы", "slots": slots, "text": s.desc});
    }
    v
}

// ---------- команды ----------

/// "~", "~-2", "5" → координата (base — своя позиция для «~»).
fn coord(s: &str, base: i32) -> Option<i32> {
    match s.strip_prefix('~') {
        Some("") => Some(base),
        Some(d) => d.parse::<i32>().ok().map(|d| base + d),
        None => s.parse().ok(),
    }
}

impl Conn {
    pub fn skill_level(&self, id: &str) -> u32 {
        self.sh.skill_level(self.eid, id)
    }

    /// Максимум здоровья (выносливость).
    pub fn max_health(&self) -> f32 {
        max_health(self.skill_level("endurance"))
    }

    /// /skills …
    pub fn skills_command(&mut self, args: &[&str]) {
        let admin = self.can("skills.admin");
        match args {
            [] => {
                view_set(self.eid, None);
                self.ui_open("skills");
            }
            ["top", q, ..] => {
                let Some(sk) = find_skill(q) else { return self.msg(&format!("§cНет навыка {q}. Есть: {}", ids())) };
                let mut all: HashMap<String, (String, u64)> = HashMap::new();
                for (name, xp) in cached_all_skills() {
                    all.insert(name.to_lowercase(), (name, xp.get(sk.id).copied().unwrap_or(0)));
                }
                for p in self.sh.players.lock().unwrap().values() {
                    all.insert(p.name.to_lowercase(), (p.name.clone(), p.skills.xp.get(sk.id).copied().unwrap_or(0)));
                }
                let mut v: Vec<(String, u64)> = all.into_values().filter(|e| e.1 > 0).collect();
                v.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(&b.0)));
                self.msg(&format!("§e10 лучших: {}", sk.name));
                if v.is_empty() {
                    self.msg("§7пока никого");
                }
                for (i, (n, x)) in v.iter().take(10).enumerate() {
                    self.msg(&format!("§7{}. §f{n} §7— уровень {} ({x} опыта)", i + 1, level(*x)));
                }
            }
            ["top"] => self.msg("§c/skills top <навык>"),
            [cmd @ ("set" | "addxp"), nick, q, n] if admin => {
                let Some(sk) = find_skill(q) else { return self.msg(&format!("§cНет навыка {q}. Есть: {}", ids())) };
                let Ok(n) = n.parse::<u64>() else { return self.msg(&format!("§c/skills {cmd} <ник> <навык> <число>")) };
                let set = *cmd == "set";
                if set && !(1..=MAX_LEVEL as u64).contains(&n) {
                    return self.msg("§cУровень 1–99");
                }
                let target = if set { xp_for(n as u32) } else { 0 };
                let res = self.skills_edit(nick, sk.id, move |x| if set { target } else { x.saturating_add(n) });
                match res {
                    Some(x) => self.msg(&format!("§a{nick}: «{}» — уровень {}, опыт {x}", sk.name, level(x))),
                    None => self.msg("§cНет такого игрока"),
                }
            }
            ["reset", nick] if admin => {
                let online = self.sh.players.lock().unwrap().iter().find(|(_, p)| p.name.eq_ignore_ascii_case(nick)).map(|(e, _)| *e);
                match online {
                    Some(eid) => {
                        for s in SKILLS.iter() {
                            self.sh.skill_change(eid, s.id, false, |_| 0);
                        }
                        if let Some(p) = self.sh.players.lock().unwrap().get_mut(&eid) {
                            p.skills.visited.clear();
                        }
                        self.msg(&format!("§a{nick}: навыки сброшены"));
                    }
                    None if crate::accounts::save_skills(nick, &BTreeMap::new(), Some(&[])) => self.msg(&format!("§a{nick}: навыки сброшены")),
                    None => self.msg("§cНет такого игрока"),
                }
            }
            // защита от фарма: позицию снова считать естественной (бот после проверки возвращает блок)
            ["unplace", x, y, z] if admin => {
                let (px, py, pz) = self.cur_pos();
                match (coord(x, px.floor() as i32), coord(y, py.floor() as i32), coord(z, pz.floor() as i32)) {
                    (Some(x), Some(y), Some(z)) => {
                        let was = self.sh.placed.lock().unwrap().forget(self.wid, x, y, z);
                        self.msg(&format!("§a{x} {y} {z}: {}", if was { "снова естественный блок" } else { "и так естественный (не отмечен)" }));
                    }
                    _ => self.msg("§c/skills unplace <x> <y> <z> (можно ~)"),
                }
            }
            [nick] if admin && !matches!(*nick, "set" | "addxp" | "reset" | "unplace") => {
                view_set(self.eid, Some(nick.to_string()));
                self.ui_open("skills");
            }
            _ if admin => self.msg("§c/skills, /skills top <навык>, /skills <ник>, /skills set|addxp <ник> <навык> <уровень|опыт>, /skills reset <ник>, /skills unplace <x> <y> <z>"),
            _ => self.msg("§c/skills — окно навыков, /skills top <навык> — 10 лучших"),
        }
    }

    /// Изменить опыт навыка игрока (онлайн — сразу с сообщениями и эффектами; нет — в профиле). Some(новый опыт).
    fn skills_edit(&self, nick: &str, id: &str, f: impl FnOnce(u64) -> u64) -> Option<u64> {
        let online = self.sh.players.lock().unwrap().iter().find(|(_, p)| p.name.eq_ignore_ascii_case(nick)).map(|(e, _)| *e);
        if let Some(eid) = online {
            self.sh.skill_change(eid, id, false, f);
            return self.sh.players.lock().unwrap().get(&eid).map(|p| p.skills.xp.get(id).copied().unwrap_or(0));
        }
        let (mut xp, _) = crate::accounts::load_skills(nick)?;
        let v = f(xp.get(id).copied().unwrap_or(0));
        xp.insert(id.to_string(), v);
        crate::accounts::save_skills(nick, &xp, None).then_some(v)
    }
}

fn ids() -> String {
    SKILLS.iter().map(|s| s.id).collect::<Vec<_>>().join(", ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn curve() {
        assert_eq!(xp_for(1), 0);
        assert_eq!(xp_for(2), 83);
        assert_eq!(xp_for(10), 1154);
        assert_eq!(xp_for(50), 101_333);
        assert_eq!(xp_for(99), 13_034_431);
        assert_eq!(level(0), 1);
        assert_eq!(level(82), 1);
        assert_eq!(level(83), 2);
        assert_eq!(level(101_333), 50);
        assert_eq!(level(101_332), 49);
        assert_eq!(level(13_034_431), 99);
        assert_eq!(level(u64::MAX), 99);
        assert_eq!(level(200_000), 56);
        assert_eq!(xp_for(57), 203_254);
        assert_eq!(progress(0), 0);
        assert_eq!(progress(13_034_431), 100);
    }

    #[test]
    fn blocks() {
        assert_eq!(block_xp(2 << 4), Some(("mining", 1)));
        assert_eq!(block_xp(1 << 4 | 5), Some(("mining", 2))); // андезит
        assert_eq!(block_xp(56 << 4), Some(("mining", 60)));
        assert_eq!(block_xp(129 << 4), Some(("mining", 80)));
        assert_eq!(block_xp(17 << 4 | 2), Some(("gathering", 6)));
        assert_eq!(block_xp(59 << 4 | 3), None); // незрелая пшеница
        assert_eq!(block_xp(59 << 4 | 7), Some(("gathering", 4)));
        assert_eq!(block_xp(206 << 4), Some(("mining", 60))); // платиновая руда (редкая, планеты v2)
        assert_eq!(block_xp(211 << 4), Some(("mining", 40))); // латунная — как была
        let id = |n: &str| crate::blocks::id_by_name(n).expect(n) << 4;
        for (n, want) in [
            ("mc189_iron_ore", ("mining", 20)), ("mc189_copper_ore", ("mining", 20)), ("mc189_flint_ore", ("mining", 20)),
            ("mc189_nickel_ore", ("mining", 20)), ("mc189_ai_scrap", ("mining", 20)), ("mc189_titanium_ore", ("mining", 35)),
            ("mc189_cobalt_ore", ("mining", 35)), ("mc189_silver_ore", ("mining", 35)), ("mc189_tungsten_ore", ("mining", 35)),
            ("mc189_cryo_ice", ("mining", 35)), ("mc189_obsidian_shale", ("mining", 35)), ("mc189_uranium_ore", ("mining", 60)),
            ("mc189_rare_earth_ore", ("mining", 60)), ("mc189_solar_quartz_ore", ("mining", 60)), ("mc189_plasma_crystal_ore", ("mining", 60)),
            ("mc189_nanochip_node", ("mining", 60)), ("mc189_ai_core", ("mining", 120)), ("mc189_biomass", ("gathering", 4)),
            ("mc189_healing_herb", ("gathering", 6)), ("mc189_toxic_mushroom", ("gathering", 6)),
        ] {
            assert_eq!(block_xp(id(n)), Some(want), "{n}");
        }
        assert!(is_ore(id("mc189_ai_core")) && is_ore(id("mc189_cryo_ice")) && !is_ore(id("mc189_biomass")));
        assert_eq!(block_xp(204 << 4), Some(("mining", 60))); // метеорит
        assert_eq!(block_xp(0), None);
        assert_eq!(block_xp(20 << 4), None); // стекло
        assert!(is_ore(56 << 4) && is_ore(206 << 4) && !is_ore(1 << 4) && !is_ore(3 << 4));
    }

    #[test]
    fn bonus() {
        // бонус — с 2-го уровня: на 1-м ровно база
        assert_eq!(speed_mult(1), 1.0);
        assert!((speed_mult(99) - 1.245).abs() < 1e-9);
        assert!((turn_mult(51) - 1.1).abs() < 1e-9);
        assert!((warp_cooldown_mult(51) - 0.8).abs() < 1e-9);
        assert_eq!(haste(39), 0);
        assert_eq!(haste(40), 1);
        assert_eq!(haste(80), 2);
        assert_eq!(max_health(24), 20.0);
        assert_eq!(max_health(25), 22.0);
        assert_eq!(max_health(99), 28.0);
        assert!((double_chance(99) - 0.49).abs() < 1e-9);
    }

    #[test]
    fn farm_protection() {
        let dir = std::env::temp_dir().join(format!("mc189-placed-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let mut p = Placed::load(vec![dir.clone()]);
        p.mark(0, 1, -5, 3);
        assert!(p.is_placed(0, 1, -5, 3));
        p.save();
        let mut q = Placed::load(vec![dir.clone()]);
        assert!(q.is_placed(0, 1, -5, 3));
        assert!(q.forget(0, 1, -5, 3)); // сломан — опыта нет, позиция забыта
        assert!(!q.is_placed(0, 1, -5, 3));
        assert!(!q.forget(0, 1, -5, 3));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn window_json() {
        let mut xp = BTreeMap::new();
        xp.insert("mining".to_string(), 200_000u64);
        let v = window(None, &xp, "all", "");
        assert_eq!(v["items"].as_array().unwrap().len(), 13);
        assert_eq!(v["selected"], "melee");
        let v = window(None, &xp, "gather", "mining");
        assert_eq!(v["items"].as_array().unwrap().len(), 3);
        assert_eq!(v["detail"]["title"], "Шахтёрство");
        assert_eq!(v["items"][0]["right"], "56");
        assert!(v["detail"]["slots"].as_array().unwrap().iter().any(|s| s["value"] == "I" && s["dim"] == false));
        assert!(v["detail"]["slots"].as_array().unwrap().iter().any(|s| s["label"] == "на 80 ур.: Спешка" && s["dim"] == true));
        let v = window(Some("Kto"), &xp, "craft", "mining");
        assert_eq!(v["selected"], "engineering");
        assert_eq!(v["items"][0]["sub"], "Уровень 1 · 0 %"); // Инженерия живая
        assert_eq!(v["items"][1]["sub"], "Скоро");
        assert_eq!(v["title"], "НАВЫКИ: Kto");
    }
}
