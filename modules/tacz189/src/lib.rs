//! Модуль tacz189: огнестрельное оружие по мотивам TACZ (Timeless and Classics Zero). Код TACZ не используется —
//! только числа из его ak47_data.json (параметры оружия). Модели, анимации и звуки TACZ — в клиентской части (PR 2–3).
//!
//! Оружие — предмет (id из конфига), патроны в магазине хранятся в «уроне» предмета. Патроны — отдельный предмет.
//! Управление без клиентского мода: ПКМ — выстрел (зажата — автоогонь), Q — перезарядка (предмет не выбрасывается).
//! Клиентский мод шлёт канал MC189|Gun: 1 байт действия (см. `GunAction`).
//! Команды: /gun give [оружие] [ник], /gun ammo [кол-во] [ник] (право tacz.give), /gun mode, /gun reload, /gun list.
//! Конфиг: module/tacz189/guns.json (нет — пишется пример из модуля).
use mc189_module_api::*;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const DEFAULT_CFG: &str = include_str!("../guns.json");
const TICK: Duration = Duration::from_millis(50);
/// ПКМ при зажатой кнопке клиент 1.8.9 повторяет раз в 4 тика — столько держим «спуск нажат» после события
const RIGHT_HOLD: Duration = Duration::from_millis(260);

// ---------- конфиг ----------

/// Версия конфига: 0/1 — оружие и патроны были ванильными предметами (418 золотая конская броня, 371 золотой
/// самородок); 2 — свои 3D-предметы ядра (server/items/items.json): АК-47 5200, патрон 7.62×39 5201.
const CFG_VERSION: u32 = 2;
/// Замены id при переходе на версию 2 (только точные старые значения — свои id владельца не трогаем).
const V2_GUN_ITEMS: [(i16, i16); 1] = [(418, 5200)];
const V2_AMMO_ITEMS: [(i16, i16); 1] = [(371, 5201)];

#[derive(Deserialize, Serialize, Clone)]
struct Cfg {
    #[serde(default)]
    version: u32,
    guns: HashMap<String, Gun>,
    ammo: HashMap<String, Ammo>,
}

#[derive(Deserialize, Serialize, Clone)]
struct Ammo {
    name: String,
    item: i16,
}

#[derive(Deserialize, Serialize, Clone)]
struct Gun {
    name: String,
    item: i16,
    ammo: String,
    magazine: i16,
    rpm: f64,
    modes: Vec<Mode>,
    /// закрытый затвор: при перезарядке с патроном в патроннике — магазин + 1
    closed_bolt: bool,
    /// спад урона: [до расстояния, урон], по возрастанию расстояния
    damage: Vec<(f64, f32)>,
    head: f32,
    bullet: Bullet,
    reload_tactical: Reload,
    reload_empty: Reload,
    /// доставание, с
    draw: f64,
    spread: Spread,
    sounds: Sounds,
}

#[derive(Deserialize, Serialize, Clone, Copy)]
struct Bullet {
    /// блоков за тик (20 тиков в секунду)
    speed: f64,
    /// блоков за тик² вниз
    gravity: f64,
    /// доля скорости, теряемая за тик
    friction: f64,
    life_ticks: u32,
    /// сколько целей пробивает
    pierce: u32,
}

#[derive(Deserialize, Serialize, Clone, Copy)]
struct Reload {
    /// когда патроны попадают в оружие, с
    feed: f64,
    /// когда можно снова стрелять, с
    cooldown: f64,
}

/// Разброс в градусах (как inaccuracy у снарядов игры: по каждой оси треугольное распределение ±угол).
#[derive(Deserialize, Serialize, Clone, Copy)]
struct Spread {
    stand: f64,
    #[serde(rename = "move")]
    moving: f64,
    sneak: f64,
    aim: f64,
}

#[derive(Deserialize, Serialize, Clone)]
struct Sounds {
    shoot: String,
    dry: String,
    reload_tactical: String,
    reload_empty: String,
    draw: String,
    hit: String,
    hit_block: String,
}

#[derive(Deserialize, Serialize, Clone, Copy, PartialEq, Eq, Debug)]
#[serde(rename_all = "lowercase")]
enum Mode {
    Auto,
    Semi,
}

impl Gun {
    fn damage_at(&self, dist: f64) -> f32 {
        self.damage.iter().find(|(d, _)| dist <= *d).or(self.damage.last()).map_or(0.0, |x| x.1)
    }
    fn interval(&self) -> Duration {
        Duration::from_secs_f64(60.0 / self.rpm.max(1.0))
    }
}

fn cfg_path() -> std::path::PathBuf {
    std::path::Path::new("module").join("tacz189").join("guns.json")
}

/// Конфиг с диска; нет файла — записать пример; ошибка — пример из модуля (и сообщение в консоль).
fn load_cfg(s: &Server) -> Cfg {
    let def: Cfg = serde_json::from_str(DEFAULT_CFG).expect("guns.json модуля");
    let p = cfg_path();
    match std::fs::read_to_string(&p) {
        Ok(t) => match serde_json::from_str::<Cfg>(&t) {
            Ok(mut c) => {
                if migrate(&mut c) {
                    s.log(&format!("{}: конфиг обновлён до версии {CFG_VERSION} (оружие и патроны — свои предметы 5200/5201)", p.display()));
                    match serde_json::to_string_pretty(&c) {
                        Ok(j) => {
                            let tmp = p.with_extension("json.tmp");
                            if std::fs::write(&tmp, j).is_err() || std::fs::rename(&tmp, &p).is_err() {
                                s.log(&format!("{}: не удалось записать обновлённый конфиг", p.display()));
                            }
                        }
                        Err(e) => s.log(&format!("конфиг не сериализован: {e}")),
                    }
                }
                c
            }
            Err(e) => {
                s.log(&format!("{}: {e} — беру конфиг по умолчанию", p.display()));
                def
            }
        },
        Err(_) => {
            if let Some(d) = p.parent() {
                let _ = std::fs::create_dir_all(d);
            }
            let tmp = p.with_extension("json.tmp");
            if std::fs::write(&tmp, DEFAULT_CFG).is_ok() {
                let _ = std::fs::rename(&tmp, &p);
            }
            def
        }
    }
}

/// Старый конфиг (версия < CFG_VERSION) → новые id предметов. true — что-то поменялось (надо записать).
fn migrate(c: &mut Cfg) -> bool {
    if c.version >= CFG_VERSION {
        return false;
    }
    for g in c.guns.values_mut() {
        if let Some(&(_, new)) = V2_GUN_ITEMS.iter().find(|(old, _)| *old == g.item) {
            g.item = new;
        }
    }
    for a in c.ammo.values_mut() {
        if let Some(&(_, new)) = V2_AMMO_ITEMS.iter().find(|(old, _)| *old == a.item) {
            a.item = new;
        }
    }
    c.version = CFG_VERSION;
    true
}

// ---------- состояние ----------

/// Действия канала MC189|Gun (первый байт).
#[repr(u8)]
enum GunAction {
    Release = 0,
    Press = 1,
    Reload = 2,
    Mode = 3,
    AimOn = 4,
    AimOff = 5,
}

struct ReloadState {
    slot: i32,
    gun: String,
    empty: bool,
    feed_at: Instant,
    done_at: Instant,
    fed: bool,
}

#[derive(Default)]
struct Ps {
    /// что в руке на прошлом тике: ячейка и id
    held: Option<(i32, i16)>,
    last_pos: Option<(u32, f64, f64, f64)>,
    moving: bool,
    pressed: bool,
    right_until: Option<Instant>,
    next_shot: Option<Instant>,
    draw_until: Option<Instant>,
    dry_at: Option<Instant>,
    reload: Option<ReloadState>,
    modes: HashMap<String, Mode>,
    aiming: bool,
    bar_tick: u32,
}

struct Shot {
    world: u32,
    shooter: Player,
    shooter_name: String,
    gun: String,
    pos: [f64; 3],
    vel: [f64; 3],
    dist: f64,
    ticks: u32,
    pierce: u32,
    hit: Vec<Player>,
}

struct St {
    cfg: Cfg,
    ps: HashMap<Player, Ps>,
    shots: Vec<Shot>,
    rng: u64,
}

impl St {
    fn rnd(&mut self) -> f64 {
        // xorshift64*
        self.rng ^= self.rng >> 12;
        self.rng ^= self.rng << 25;
        self.rng ^= self.rng >> 27;
        (self.rng.wrapping_mul(0x2545F4914F6CDD1D) >> 11) as f64 / (1u64 << 53) as f64
    }

    fn gun_by_item(&self, id: i16) -> Option<(String, Gun)> {
        self.cfg.guns.iter().find(|(_, g)| g.item == id).map(|(k, g)| (k.clone(), g.clone()))
    }

    fn ammo_item(&self, g: &Gun) -> Option<i16> {
        self.cfg.ammo.get(&g.ammo).map(|a| a.item)
    }

    fn mode(&mut self, p: Player, key: &str, g: &Gun) -> Mode {
        let def = g.modes.first().copied().unwrap_or(Mode::Semi);
        *self.ps.entry(p).or_default().modes.entry(key.to_string()).or_insert(def)
    }
}

#[derive(Default)]
struct Tacz {
    st: Arc<Mutex<Option<St>>>,
    stop: Arc<AtomicBool>,
    th: Mutex<Option<std::thread::JoinHandle<()>>>,
}

fn now() -> Instant {
    Instant::now()
}

fn seed() -> u64 {
    let t = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(1, |d| d.as_nanos() as u64);
    t | 1
}

/// Ячейка окна выбранного предмета и он сам.
fn held(s: &Server, p: Player) -> Option<(i32, Item, PlayerInfo)> {
    let info = s.player_info(p)?;
    let slot = 36 + info.held as i32;
    let it = s.get_slot(p, slot)?;
    Some((slot, it, info))
}

/// Сколько патронов этого вида у игрока (рюкзак и хотбар).
fn count_ammo(s: &Server, p: Player, ammo: i16) -> u32 {
    (9..45).filter_map(|i| s.get_slot(p, i)).filter(|it| it.id == ammo && !it.is_empty()).map(|it| it.count as u32).sum()
}

/// Забрать до n патронов; вернуть, сколько забрано.
fn take_ammo(s: &Server, p: Player, ammo: i16, n: u32) -> u32 {
    let mut left = n;
    for i in (9..45).rev() {
        if left == 0 {
            break;
        }
        let Some(it) = s.get_slot(p, i) else { continue };
        if it.id != ammo || it.is_empty() {
            continue;
        }
        let k = left.min(it.count as u32);
        let rest = if it.count as u32 > k { Item::new(it.id, it.count - k as u8, it.damage) } else { Item::EMPTY };
        if s.set_slot(p, i, Some(ammo), rest) {
            left -= k;
        }
    }
    n - left
}

/// Положить предмет: сначала хотбар, потом рюкзак (только в пустые ячейки). false — места нет.
fn give(s: &Server, p: Player, it: Item) -> bool {
    (36..45).chain(9..36).any(|i| s.get_slot(p, i).is_some_and(|c| c.is_empty()) && s.set_slot(p, i, Some(-1), it))
}

fn dir_of(yaw: f32, pitch: f32) -> [f64; 3] {
    let (y, p) = ((yaw as f64).to_radians(), (pitch as f64).to_radians());
    [-y.sin() * p.cos(), -p.sin(), y.cos() * p.cos()]
}

impl Tacz {
    /// Выстрел, если можно. Вызывать под замком состояния.
    fn try_fire(&self, s: &Server, st: &mut St, p: Player) -> bool {
        let Some((slot, it, info)) = held(s, p) else { return false };
        if info.gamemode == 3 || info.health <= 0.0 {
            return false;
        }
        let Some((key, g)) = st.gun_by_item(it.id) else { return false };
        let t = now();
        let ps = st.ps.entry(p).or_default();
        if ps.reload.is_some() || ps.draw_until.is_some_and(|d| t < d) || ps.next_shot.is_some_and(|n| t < n) {
            return false;
        }
        let Some(pos) = s.player_pos(p) else { return false };
        let eye = [pos.x, pos.y + if info.sneaking { 1.54 } else { 1.62 }, pos.z];
        if it.damage <= 0 {
            // пусто: щелчок не чаще раза в 0.3 с
            if ps.dry_at.map_or(true, |d| t.duration_since(d) > Duration::from_millis(300)) {
                ps.dry_at = Some(t);
                s.play_sound(pos.world, eye[0], eye[1], eye[2], &g.sounds.dry, 0.6, 1.6, 16.0);
            }
            return false;
        }
        if !s.set_slot(p, slot, Some(g.item), Item::new(it.id, it.count, it.damage - 1)) {
            return false;
        }
        // следующий выстрел — от прошлого срока (ровный темп), но не раньше чем через интервал от «сейчас» после паузы
        let iv = g.interval();
        ps.next_shot = Some(match ps.next_shot {
            Some(n) if t.duration_since(n) < TICK => n + iv,
            _ => t + iv,
        });
        let spread = if ps.aiming {
            g.spread.aim
        } else if info.sneaking {
            g.spread.sneak
        } else if ps.moving {
            g.spread.moving
        } else {
            g.spread.stand
        };
        let mut d = dir_of(pos.yaw, pos.pitch);
        // как у снарядов игры: к каждой оси треугольный шум ±0.0172275·разброс
        for c in d.iter_mut() {
            *c += (st.rnd() - st.rnd()) * 0.0172275 * spread;
        }
        let n = (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt();
        let v = [d[0] / n * g.bullet.speed, d[1] / n * g.bullet.speed, d[2] / n * g.bullet.speed];
        s.play_sound(pos.world, eye[0], eye[1], eye[2], &g.sounds.shoot, 4.0, 1.0, 128.0);
        let name = s.player_name(p).unwrap_or_default();
        let mut shot = Shot { world: pos.world, shooter: p, shooter_name: name, gun: key, pos: eye, vel: v, dist: 0.0, ticks: 0, pierce: g.bullet.pierce.max(1), hit: vec![] };
        // первый отрезок — сразу (в упор попадание без задержки тика)
        if step_shot(s, &st.cfg, &mut shot) {
            st.shots.push(shot);
        }
        st.ps.entry(p).or_default().bar_tick = 0;
        true
    }

    fn start_reload(&self, s: &Server, st: &mut St, p: Player) -> bool {
        let Some((slot, it, info)) = held(s, p) else { return false };
        let Some((key, g)) = st.gun_by_item(it.id) else { return false };
        let t = now();
        let ps = st.ps.entry(p).or_default();
        if ps.reload.is_some() || ps.draw_until.is_some_and(|d| t < d) {
            return true;
        }
        let full = g.magazine + if g.closed_bolt && it.damage > 0 { 1 } else { 0 };
        if it.damage >= full {
            return true;
        }
        let creative = info.gamemode == 1;
        let ammo = st.ammo_item(&g);
        if !creative && ammo.map_or(true, |a| count_ammo(s, p, a) == 0) {
            let an = st.cfg.ammo.get(&g.ammo).map_or(g.ammo.clone(), |a| a.name.clone());
            s.action_bar(p, &format!("§cНет патронов {an}"));
            return true;
        }
        let empty = it.damage <= 0;
        let r = if empty { g.reload_empty } else { g.reload_tactical };
        let ps = st.ps.entry(p).or_default();
        ps.reload = Some(ReloadState {
            slot,
            gun: key,
            empty,
            feed_at: t + Duration::from_secs_f64(r.feed),
            done_at: t + Duration::from_secs_f64(r.cooldown.max(r.feed)),
            fed: false,
        });
        ps.pressed = false;
        ps.right_until = None;
        ps.bar_tick = 0;
        if let Some(pos) = s.player_pos(p) {
            let snd = if empty { &g.sounds.reload_empty } else { &g.sounds.reload_tactical };
            s.play_sound(pos.world, pos.x, pos.y + 1.0, pos.z, snd, 0.8, 0.8, 24.0);
        }
        true
    }

    fn switch_mode(&self, s: &Server, st: &mut St, p: Player) {
        let Some((_, it, _)) = held(s, p) else { return };
        let Some((key, g)) = st.gun_by_item(it.id) else { return };
        let cur = st.mode(p, &key, &g);
        let i = g.modes.iter().position(|m| *m == cur).unwrap_or(0);
        let next = g.modes.get((i + 1) % g.modes.len().max(1)).copied().unwrap_or(cur);
        let ps = st.ps.entry(p).or_default();
        ps.modes.insert(key, next);
        ps.bar_tick = 0;
    }

    /// Тик (20 в секунду): автоогонь, перезарядка, доставание, пули, строка над хотбаром.
    fn tick(&self, s: &Server) {
        let mut g = self.st.lock().unwrap();
        let Some(st) = g.as_mut() else { return };
        let online = s.players();
        st.ps.retain(|p, _| online.contains(p));
        let t = now();
        for &p in &online {
            let Some((slot, it, info)) = held(s, p) else { continue };
            let pos = s.player_pos(p);
            let gun = st.gun_by_item(it.id);
            let ps = st.ps.entry(p).or_default();
            // движение (для разброса)
            if let Some(pos) = pos {
                if let Some((w, x, y, z)) = ps.last_pos {
                    let d2 = (pos.x - x).powi(2) + (pos.y - y).powi(2) + (pos.z - z).powi(2);
                    ps.moving = w == pos.world && d2 > 0.05 * 0.05;
                }
                ps.last_pos = Some((pos.world, pos.x, pos.y, pos.z));
            }
            // смена предмета в руке: отмена перезарядки, доставание
            let now_held = Some((slot, it.id));
            if ps.held != now_held {
                ps.held = now_held;
                ps.reload = None;
                ps.pressed = false;
                ps.right_until = None;
                ps.bar_tick = 0;
                if let (Some((_, gn)), Some(pos)) = (&gun, pos) {
                    ps.draw_until = Some(t + Duration::from_secs_f64(gn.draw));
                    s.play_sound(pos.world, pos.x, pos.y + 1.0, pos.z, &gn.sounds.draw, 0.5, 1.2, 16.0);
                }
            }
            let Some((key, gn)) = gun else { continue };
            // перезарядка
            if let Some(r) = ps.reload.as_mut() {
                if r.slot != slot || r.gun != key {
                    ps.reload = None;
                } else {
                    if !r.fed && t >= r.feed_at {
                        r.fed = true;
                        let full = gn.magazine + if gn.closed_bolt && !r.empty { 1 } else { 0 };
                        let need = (full - it.damage).max(0) as u32;
                        let got = if info.gamemode == 1 {
                            need
                        } else {
                            match st.cfg.ammo.get(&gn.ammo).map(|a| a.item) {
                                Some(a) => take_ammo(s, p, a, need),
                                None => 0,
                            }
                        };
                        if got > 0 {
                            s.set_slot(p, slot, Some(gn.item), Item::new(it.id, it.count, it.damage + got as i16));
                        }
                        ps.bar_tick = 0;
                    }
                    if t >= r.done_at {
                        ps.reload = None;
                        ps.bar_tick = 0;
                    }
                }
            }
            let ps = st.ps.entry(p).or_default();
            let right = ps.right_until.is_some_and(|u| t < u);
            let trigger = ps.pressed || right;
            let mode = st.mode(p, &key, &gn);
            if trigger && mode == Mode::Auto {
                // за тик — сколько успевает по темпу (до 3)
                for _ in 0..3 {
                    if !self.try_fire(s, st, p) {
                        break;
                    }
                    if st.ps.get(&p).and_then(|x| x.next_shot).is_some_and(|n| n > t + TICK) {
                        break;
                    }
                }
            }
            // строка над хотбаром раз в секунду или после изменений
            let ps = st.ps.entry(p).or_default();
            if ps.bar_tick == 0 {
                let ammo_total = st.cfg.ammo.get(&gn.ammo).map(|a| count_ammo(s, p, a.item)).unwrap_or(0);
                let ps = st.ps.entry(p).or_default();
                let state = if ps.reload.is_some() { " §e· перезарядка" } else { "" };
                let m = if mode == Mode::Auto { "авто" } else { "одиночный" };
                let a = if info.gamemode == 1 { "∞".to_string() } else { ammo_total.to_string() };
                s.action_bar(p, &format!("§f{} §e{}§7/{} §8| §7{m} §8| §7запас {a}{state}", gn.name, it.damage.max(0), gn.magazine));
            }
            let ps = st.ps.entry(p).or_default();
            ps.bar_tick = (ps.bar_tick + 1) % 20;
        }
        // пули
        let cfg = st.cfg.clone();
        st.shots.retain_mut(|sh| step_shot(s, &cfg, sh));
    }
}

/// Один тик полёта пули: отрезок, попадания, гравитация. false — пуля закончилась.
fn step_shot(s: &Server, cfg: &Cfg, sh: &mut Shot) -> bool {
    let Some(g) = cfg.guns.get(&sh.gun) else { return false };
    if sh.ticks >= g.bullet.life_ticks {
        return false;
    }
    sh.ticks += 1;
    let len = (sh.vel[0].powi(2) + sh.vel[1].powi(2) + sh.vel[2].powi(2)).sqrt();
    if len < 1e-6 {
        return false;
    }
    let mut from = sh.pos;
    let mut left = len;
    // несколько попаданий за отрезок (пробитие): после игрока идём дальше от точки попадания
    loop {
        let skip = if sh.hit.is_empty() { Some(sh.shooter) } else { None };
        let mut h = s.raycast(sh.world, from, sh.vel, left, skip);
        // уже задетые этой пулей и стрелок — пропустить (луч чуть дальше их)
        while h.kind == Hit::PLAYER && (h.player == sh.shooter || sh.hit.contains(&h.player)) {
            let adv = h.dist + 0.31;
            if adv >= left {
                h = Hit::default();
                break;
            }
            from = [from[0] + sh.vel[0] / len * adv, from[1] + sh.vel[1] / len * adv, from[2] + sh.vel[2] / len * adv];
            left -= adv;
            h = s.raycast(sh.world, from, sh.vel, left, Some(sh.shooter));
        }
        match h.kind {
            Hit::PLAYER => {
                let dist = sh.dist + (len - left) + h.dist;
                let dmg = g.damage_at(dist) * if h.head { g.head } else { 1.0 };
                let why = format!("застрелен игроком {} ({}{})", sh.shooter_name, g.name, if h.head { ", в голову" } else { "" });
                s.damage_player(h.player, dmg, &why);
                if let Some(sp) = s.player_pos(sh.shooter) {
                    s.play_sound(sp.world, sp.x, sp.y + 1.0, sp.z, &g.sounds.hit, 0.6, if h.head { 1.3 } else { 1.0 }, 2.0);
                }
                sh.hit.push(h.player);
                sh.pierce = sh.pierce.saturating_sub(1);
                if sh.pierce == 0 {
                    return false;
                }
                let adv = h.dist + 0.31;
                if adv >= left {
                    break;
                }
                from = [from[0] + sh.vel[0] / len * adv, from[1] + sh.vel[1] / len * adv, from[2] + sh.vel[2] / len * adv];
                left -= adv;
            }
            Hit::BLOCK => {
                s.play_sound(sh.world, h.x, h.y, h.z, &g.sounds.hit_block, 0.4, 1.4, 24.0);
                return false;
            }
            _ => break,
        }
    }
    for a in 0..3 {
        sh.pos[a] += sh.vel[a];
    }
    sh.dist += len;
    sh.vel[1] -= g.bullet.gravity;
    let k = 1.0 - g.bullet.friction;
    for v in sh.vel.iter_mut() {
        *v *= k;
    }
    true
}

impl Module for Tacz {
    fn enable(&self, s: &Server) {
        s.register_command("gun", "оружие: /gun give|ammo|mode|reload|list");
        let cfg = load_cfg(s);
        s.log(&format!("оружие: {}", cfg.guns.values().map(|g| format!("{} (предмет {})", g.name, g.item)).collect::<Vec<_>>().join(", ")));
        *self.st.lock().unwrap() = Some(St { cfg, ps: HashMap::new(), shots: Vec::new(), rng: seed() });
        self.stop.store(false, Ordering::SeqCst);
        // Server живёт, пока модуль загружен; поток останавливается в disable до выгрузки
        let srv: &'static Server = unsafe { &*(s as *const Server) };
        let me = Tacz { st: self.st.clone(), stop: self.stop.clone(), th: Mutex::new(None) };
        let h = std::thread::Builder::new()
            .name("tacz189".into())
            .spawn(move || {
                let mut next = Instant::now();
                while !me.stop.load(Ordering::SeqCst) {
                    if std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| me.tick(srv))).is_err() {
                        srv.log("паника в тике — состояние сброшено");
                        if let Ok(mut g) = me.st.lock() {
                            if let Some(st) = g.as_mut() {
                                st.shots.clear();
                                st.ps.clear();
                            }
                        }
                    }
                    next += TICK;
                    let n = Instant::now();
                    if next > n {
                        std::thread::sleep(next - n);
                    } else {
                        next = n;
                    }
                }
            })
            .expect("поток tacz189");
        *self.th.lock().unwrap() = Some(h);
    }

    fn disable(&self, _s: &Server) {
        self.stop.store(true, Ordering::SeqCst);
        if let Some(h) = self.th.lock().unwrap().take() {
            let _ = h.join();
        }
        *self.st.lock().unwrap() = None;
    }

    fn quit(&self, _s: &Server, p: Player) {
        if let Some(st) = self.st.lock().unwrap().as_mut() {
            st.ps.remove(&p);
        }
    }

    fn use_item(&self, s: &Server, p: Player, kind: u32, _slot: i32, item: Item) -> bool {
        let mut g = self.st.lock().unwrap();
        let Some(st) = g.as_mut() else { return false };
        let Some((key, gun)) = st.gun_by_item(item.id) else { return false };
        match kind {
            use_kind::RIGHT => {
                match st.mode(p, &key, &gun) {
                    Mode::Auto => {
                        st.ps.entry(p).or_default().right_until = Some(now() + RIGHT_HOLD);
                        self.try_fire(s, st, p);
                    }
                    Mode::Semi => {
                        self.try_fire(s, st, p);
                    }
                }
                true
            }
            use_kind::DROP => {
                self.start_reload(s, st, p);
                true
            }
            _ => false,
        }
    }

    fn plugin_message(&self, s: &Server, p: Player, channel: &str, data: &[u8]) -> bool {
        if channel != "MC189|Gun" {
            return false;
        }
        let mut g = self.st.lock().unwrap();
        let Some(st) = g.as_mut() else { return true };
        let Some(&a) = data.first() else { return true };
        match a {
            x if x == GunAction::Press as u8 => {
                st.ps.entry(p).or_default().pressed = true;
                // первый выстрел сразу (одиночный — только он)
                self.try_fire(s, st, p);
            }
            x if x == GunAction::Release as u8 => st.ps.entry(p).or_default().pressed = false,
            x if x == GunAction::Reload as u8 => {
                self.start_reload(s, st, p);
            }
            x if x == GunAction::Mode as u8 => self.switch_mode(s, st, p),
            x if x == GunAction::AimOn as u8 => st.ps.entry(p).or_default().aiming = true,
            x if x == GunAction::AimOff as u8 => st.ps.entry(p).or_default().aiming = false,
            _ => {}
        }
        true
    }

    fn command(&self, s: &Server, p: Player, name: &str, args: &str) -> bool {
        if name != "gun" {
            return false;
        }
        let a: Vec<&str> = args.split_whitespace().collect();
        let mut g = self.st.lock().unwrap();
        let Some(st) = g.as_mut() else { return true };
        let target = |i: usize| -> Option<Player> {
            match a.get(i) {
                Some(n) => s.find_player(n),
                None => Some(p),
            }
        };
        match a.first().copied().unwrap_or("") {
            "give" => {
                if !s.has_perm(p, "tacz.give") {
                    s.send_message(p, "§cНет прав (tacz.give)");
                    return true;
                }
                let key = a.get(1).copied().unwrap_or("ak47");
                let Some(gun) = st.cfg.guns.get(key).cloned() else {
                    s.send_message(p, &format!("§cНет оружия {key}; есть: {}", st.cfg.guns.keys().cloned().collect::<Vec<_>>().join(", ")));
                    return true;
                };
                let Some(t) = target(2) else {
                    s.send_message(p, "§cИгрок не в сети");
                    return true;
                };
                if give(s, t, Item::new(gun.item, 1, gun.magazine)) {
                    s.send_message(p, &format!("§aВыдано: {} (магазин {})", gun.name, gun.magazine));
                } else {
                    s.send_message(p, "§cНет места в инвентаре");
                }
            }
            "ammo" => {
                if !s.has_perm(p, "tacz.give") {
                    s.send_message(p, "§cНет прав (tacz.give)");
                    return true;
                }
                let n: u32 = a.get(1).and_then(|x| x.parse().ok()).unwrap_or(120).min(64 * 36);
                let Some(t) = target(2) else {
                    s.send_message(p, "§cИгрок не в сети");
                    return true;
                };
                // патроны к оружию в руке, иначе к первому в конфиге (AK-47)
                let gun = held(s, t).and_then(|(_, it, _)| st.gun_by_item(it.id)).map(|x| x.1).or_else(|| st.cfg.guns.get("ak47").cloned());
                let Some(am) = gun.and_then(|g| st.cfg.ammo.get(&g.ammo).cloned()) else {
                    s.send_message(p, "§cНет патронов в конфиге");
                    return true;
                };
                let mut left = n;
                while left > 0 {
                    let k = left.min(64);
                    if !give(s, t, Item::new(am.item, k as u8, 0)) {
                        break;
                    }
                    left -= k;
                }
                s.send_message(p, &format!("§aВыдано патронов {}: {}", am.name, n - left));
            }
            "mode" => {
                self.switch_mode(s, st, p);
                if let Some((_, it, _)) = held(s, p) {
                    if let Some((key, gun)) = st.gun_by_item(it.id) {
                        let m = st.mode(p, &key, &gun);
                        s.send_message(p, &format!("§7Режим: §f{}", if m == Mode::Auto { "авто" } else { "одиночный" }));
                    }
                }
            }
            "reload" => {
                self.start_reload(s, st, p);
            }
            "list" | "" => {
                for (k, gn) in &st.cfg.guns {
                    s.send_message(p, &format!("§f{k}§7: {} — предмет {}, магазин {}, {} выстр/мин, урон {}", gn.name, gn.item, gn.magazine, gn.rpm, gn.damage.first().map_or(0.0, |d| d.1)));
                }
                s.send_message(p, "§7ПКМ — выстрел (зажать — очередь), Q — перезарядка, /gun mode — режим");
            }
            _ => {
                s.send_message(p, "§7/gun give [оружие] [ник] · /gun ammo [кол-во] [ник] · /gun mode · /gun reload · /gun list");
            }
        }
        true
    }
}

module!(Tacz, "tacz189", "0.1.0");

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn default_config_parses() {
        let c: Cfg = serde_json::from_str(DEFAULT_CFG).unwrap();
        let ak = &c.guns["ak47"];
        assert_eq!(ak.magazine, 30);
        assert_eq!(ak.interval(), Duration::from_millis(100));
        assert_eq!(ak.damage_at(10.0), 9.0);
        assert_eq!(ak.damage_at(45.0), 7.5);
        assert_eq!(ak.damage_at(500.0), 6.0);
        assert!(c.ammo.contains_key(&ak.ammo));
        assert_eq!((c.version, ak.item, c.ammo[&ak.ammo].item), (CFG_VERSION, 5200, 5201));
    }

    #[test]
    fn old_config_migrates() {
        // конфиг с сервера до версии 2: без поля version, ванильные предметы 418/371
        let old = DEFAULT_CFG.replace("\"version\": 2,", "").replace("5200", "418").replace("5201", "371");
        let mut c: Cfg = serde_json::from_str(&old).unwrap();
        assert_eq!(c.version, 0);
        assert!(migrate(&mut c));
        assert_eq!((c.guns["ak47"].item, c.ammo["762x39"].item, c.version), (5200, 5201, CFG_VERSION));
        assert!(!migrate(&mut c), "второй раз — ничего");
        // свои id владельца не трогаются
        let mut c: Cfg = serde_json::from_str(&old.replace("418", "999")).unwrap();
        migrate(&mut c);
        assert_eq!(c.guns["ak47"].item, 999);
        // записанный обратно конфиг читается и уже новой версии
        let back: Cfg = serde_json::from_str(&serde_json::to_string_pretty(&c).unwrap()).unwrap();
        assert_eq!(back.version, CFG_VERSION);
    }

    #[test]
    fn direction() {
        let d = dir_of(0.0, 0.0);
        assert!((d[2] - 1.0).abs() < 1e-9);
        let d = dir_of(90.0, 0.0);
        assert!((d[0] + 1.0).abs() < 1e-9);
        let d = dir_of(0.0, 90.0);
        assert!((d[1] + 1.0).abs() < 1e-9);
    }
}
