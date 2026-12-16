//! Модуль tacz189: огнестрельное оружие по мотивам TACZ (Timeless and Classics Zero). Код TACZ не используется —
//! только числа из его ak47_data.json (параметры оружия) и времена звуков перезарядки из ak47.animation.json.
//! Модели, анимации и звуки TACZ — в загрузчике (loader/res/assets/tacz189).
//!
//! Оружие — предмет (id из конфига), патроны в магазине хранятся в «уроне» предмета. Патроны — отдельный предмет.
//! Управление без клиентского мода: ПКМ — выстрел (зажата — автоогонь), Q — перезарядка (предмет не выбрасывается).
//! Клиентский мод шлёт канал MC189|Gun: 1 байт действия (см. `GunAction`); HELLO (6) — у игрока клиент с поддержкой
//! (docs/TACZ-CLIENT.md): ему без строки над хотбаром, ПКМ (0x08) не стреляет, Q — обычный выброс, звуки
//! `tacz189:ak47.*`, эффекты каналом MC189|GunFx (SHOT, BULLET, STATE, HIT, DRY). Старым клиентам — как раньше.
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
    /// клиентам с HELLO: номер оружия в MC189|GunFx и звуки TACZ (нет в конфиге — АК-47)
    #[serde(default)]
    fx: Fx,
}

/// Эффекты для клиентов с HELLO (docs/TACZ-CLIENT.md).
#[derive(Deserialize, Serialize, Clone)]
#[serde(default)]
struct Fx {
    /// u8 «оружие» в пакете SHOT (0 — ak47)
    id: u8,
    /// выстрел для самого стрелка (стерео, 1-е лицо) и для остальных (моно, затухает с расстоянием)
    shoot: String,
    shoot_3p: String,
    /// громкость выстрела: клиент 1.8.9 слышит на 16 × громкость блоков; дальность рассылки
    shoot_volume: f32,
    shoot_range: f64,
    dry: String,
    draw: String,
    fire_select: String,
    /// перезарядка — последовательность звуков: [секунды от начала, звук] (времена из ak47.animation.json)
    reload_tactical: Vec<(f64, String)>,
    reload_empty: Vec<(f64, String)>,
}

impl Default for Fx {
    fn default() -> Fx {
        let seq = |v: &[(f64, &str)]| v.iter().map(|(t, n)| (*t, format!("tacz189:ak47.{n}"))).collect();
        Fx {
            id: 0,
            shoot: "tacz189:ak47.shoot".into(),
            shoot_3p: "tacz189:ak47.shoot_3p".into(),
            shoot_volume: 6.0,
            shoot_range: 96.0,
            dry: "tacz189:ak47.dry".into(),
            draw: "tacz189:ak47.draw".into(),
            fire_select: "tacz189:ak47.fire_select".into(),
            reload_tactical: seq(&[(0.0, "reload_tactical"), (0.35, "reload_magout"), (0.9, "reload_mvt"), (1.4, "reload_magin"), (1.5, "reload_mvt2"), (2.05, "reload_shoulder")]),
            reload_empty: seq(&[
                (0.0, "reload_empty"),
                (0.4, "reload_empty_maghit"),
                (0.5, "reload_empty_magout"),
                (0.85, "reload_empty_magbump"),
                (1.15, "reload_empty_magin"),
                (1.3, "reload_empty_mag_drop"),
                (1.75, "reload_empty_chamber"),
                (2.05, "reload_empty_mvt"),
                (2.65, "reload_empty_shoulder"),
            ]),
        }
    }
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

/// Кто из игроков был «с HELLO» на момент выгрузки модуля: при перезагрузке модуля (`module reload`, выкладка модулей)
/// клиент HELLO заново не шлёт — без этого файла модуль считал бы всех старыми клиентами (нет MC189|GunFx: пропадают
/// анимации выстрела и перезарядки и звуки TACZ) до перезахода игрока.
fn hello_path() -> std::path::PathBuf {
    std::path::Path::new("module").join("tacz189").join("hello.reload")
}

/// Файл живёт недолго: это перезагрузка модуля, а не перезапуск сервера.
const HELLO_KEEP: Duration = Duration::from_secs(120);

fn save_hello(path: &std::path::Path, names: &[String]) {
    if names.is_empty() {
        let _ = std::fs::remove_file(path);
        return;
    }
    if let Some(d) = path.parent() {
        let _ = std::fs::create_dir_all(d);
    }
    let tmp = path.with_extension("reload.tmp");
    if std::fs::write(&tmp, names.join("
")).is_err() || std::fs::rename(&tmp, path).is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
}

/// Прочитать и удалить файл; старый (сервер перезапускался, а не модуль) — не учитывать.
fn take_hello(path: &std::path::Path, keep: Duration) -> Vec<String> {
    let fresh = std::fs::metadata(path).and_then(|m| m.modified()).ok().and_then(|t| t.elapsed().ok()).is_some_and(|age| age <= keep);
    let text = std::fs::read_to_string(path).unwrap_or_default();
    let _ = std::fs::remove_file(path);
    if !fresh {
        return Vec::new();
    }
    text.lines().map(str::trim).filter(|l| !l.is_empty() && l.len() <= 16).map(String::from).collect()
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
    /// клиент с поддержкой (docs/TACZ-CLIENT.md)
    Hello = 6,
}

/// Канал эффектов сервер → клиент и типы пакетов (первый байт).
const FX_CHANNEL: &str = "MC189|GunFx";
const FX_SHOT: u8 = 1;
const FX_BULLET: u8 = 2;
const FX_STATE: u8 = 3;
const FX_HIT: u8 = 4;
const FX_DRY: u8 = 5;
/// радиус рассылки SHOT/BULLET
const FX_RANGE: f64 = 128.0;
/// флаги BULLET
const SEG_END: u8 = 1;
const SEG_PLAYER: u8 = 2;
const SEG_BLOCK: u8 = 4;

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
    /// прислал HELLO (клиент с поддержкой)
    hello: bool,
    /// звуки перезарядки по времени (только клиентам с HELLO)
    sfx: Vec<(Instant, String)>,
    /// последнее отправленное STATE (режим, перезарядка, прицел); None — отправить заново
    sent_state: Option<(u8, u8, u8)>,
}

struct Shot {
    id: i32,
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
    /// отрезок последнего шага: откуда, куда, флаги SEG_*
    seg: Option<([f64; 3], [f64; 3], u8)>,
}

struct St {
    cfg: Cfg,
    ps: HashMap<Player, Ps>,
    shots: Vec<Shot>,
    rng: u64,
    bullet_seq: i32,
    /// урон по игрокам в этом тике (ядро применяет урон позже) — чтобы понять «убил» для HIT
    tick_dmg: HashMap<Player, f32>,
}

/// Слушатель эффектов с HELLO: игрок, положение, мировой Y нуля его клиента.
struct Listener {
    p: Player,
    pos: Pos,
    base: i32,
}

/// Кто из онлайн-игроков с HELLO (с положением) — собирается раз на тик/выстрел.
struct FxCtx {
    hello: Vec<Listener>,
    dmg: HashMap<Player, f32>,
}

impl FxCtx {
    fn new(s: &Server, st: &mut St) -> FxCtx {
        let hello = st
            .ps
            .iter()
            .filter(|(_, ps)| ps.hello)
            .filter_map(|(&p, _)| Some(Listener { p, pos: s.player_pos(p)?, base: s.client_y_base(p)? }))
            .collect();
        FxCtx { hello, dmg: std::mem::take(&mut st.tick_dmg) }
    }
    fn is_hello(&self, p: Player) -> bool {
        self.hello.iter().any(|l| l.p == p)
    }
    fn done(self, st: &mut St) {
        st.tick_dmg = self.dmg;
    }
}

/// Пакет MC189|GunFx BULLET слушателям с HELLO в радиусе FX_RANGE от отрезка (координаты — клиентские).
fn send_bullet(s: &Server, fx: &FxCtx, sh: &Shot) {
    let Some((a, b, flags)) = sh.seg else { return };
    for l in fx.hello.iter().filter(|l| l.pos.world == sh.world) {
        if seg_dist2([l.pos.x, l.pos.y, l.pos.z], a, b) > FX_RANGE * FX_RANGE {
            continue;
        }
        let base = l.base as f64;
        let mut d = Vec::with_capacity(58);
        d.push(FX_BULLET);
        d.extend_from_slice(&sh.shooter.to_be_bytes());
        d.extend_from_slice(&sh.id.to_be_bytes());
        for v in [a[0], a[1] - base, a[2], b[0], b[1] - base, b[2]] {
            d.extend_from_slice(&v.to_be_bytes());
        }
        d.push(flags);
        s.send_plugin(l.p, FX_CHANNEL, &d);
    }
}

/// Квадрат расстояния от точки p до отрезка a–b.
fn seg_dist2(p: [f64; 3], a: [f64; 3], b: [f64; 3]) -> f64 {
    let ab = [b[0] - a[0], b[1] - a[1], b[2] - a[2]];
    let ap = [p[0] - a[0], p[1] - a[1], p[2] - a[2]];
    let l2 = ab[0] * ab[0] + ab[1] * ab[1] + ab[2] * ab[2];
    let t = if l2 > 0.0 { ((ap[0] * ab[0] + ap[1] * ab[1] + ap[2] * ab[2]) / l2).clamp(0.0, 1.0) } else { 0.0 };
    let q = [a[0] + ab[0] * t - p[0], a[1] + ab[1] * t - p[1], a[2] + ab[2] * t - p[2]];
    q[0] * q[0] + q[1] * q[1] + q[2] * q[2]
}

/// Звук в точке: игрокам с HELLO — `tacz` (имя, громкость, высота, радиус), остальным — `vanilla`; None — не слышат.
fn emit(s: &Server, st: &St, world: u32, at: [f64; 3], tacz: Option<(&str, f32, f32, f64)>, vanilla: Option<(&str, f32, f32, f64)>) {
    for q in s.players() {
        let Some(pos) = s.player_pos(q) else { continue };
        if pos.world != world {
            continue;
        }
        let pick = if st.ps.get(&q).is_some_and(|x| x.hello) { tacz } else { vanilla };
        let Some((name, vol, pitch, range)) = pick else { continue };
        let d2 = (pos.x - at[0]).powi(2) + (pos.y - at[1]).powi(2) + (pos.z - at[2]).powi(2);
        if d2 <= range * range {
            s.play_sound_to(q, at[0], at[1], at[2], name, vol, pitch);
        }
    }
}

/// Наступившие звуки перезарядки игрока p — слушателям с HELLO рядом (у ног+1, радиус 16).
fn play_sfx(s: &Server, st: &mut St, p: Player) {
    let t = now();
    let Some(ps) = st.ps.get_mut(&p) else { return };
    if ps.sfx.is_empty() || ps.sfx.iter().all(|(at, _)| *at > t) {
        return;
    }
    let due: Vec<String> = ps.sfx.iter().filter(|(at, _)| *at <= t).map(|x| x.1.clone()).collect();
    ps.sfx.retain(|(at, _)| *at > t);
    let Some(pos) = s.player_pos(p) else { return };
    for n in due {
        emit(s, st, pos.world, [pos.x, pos.y + 1.0, pos.z], Some((&n, 1.0, 1.0, 16.0)), None);
    }
}

/// STATE владельцу с HELLO, если изменилось (или force): режим, перезарядка, мс до конца, прицел.
fn send_state(s: &Server, st: &mut St, p: Player, key: &str, g: &Gun, force: bool) {
    let mode = if st.mode(p, key, g) == Mode::Auto { 0u8 } else { 1u8 };
    let Some(ps) = st.ps.get_mut(&p) else { return };
    if !ps.hello {
        return;
    }
    let t = now();
    let (rk, ms) = match &ps.reload {
        Some(r) => (if r.empty { 2u8 } else { 1u8 }, r.done_at.saturating_duration_since(t).as_millis().min(i32::MAX as u128) as i32),
        None => (0, 0),
    };
    let sig = (mode, rk, ps.aiming as u8);
    if !force && ps.sent_state == Some(sig) {
        return;
    }
    ps.sent_state = Some(sig);
    let mut d = vec![FX_STATE, mode, rk];
    d.extend_from_slice(&ms.to_be_bytes());
    d.push(sig.2);
    s.send_plugin(p, FX_CHANNEL, &d);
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
        let safe = s.zone_bits(p) & zone::NO_SHOOT != 0; // регион не даёт стрелять (docs/REGIONS.md)
        if it.damage <= 0 || safe {
            // пусто: щелчок не чаще раза в 0.3 с
            if ps.dry_at.map_or(true, |d| t.duration_since(d) > Duration::from_millis(300)) {
                ps.dry_at = Some(t);
                if safe {
                    s.action_bar(p, "§cЗдесь нельзя стрелять");
                }
                let hello = ps.hello;
                emit(s, st, pos.world, eye, Some((&g.fx.dry, 0.8, 1.0, 16.0)), Some((&g.sounds.dry, 0.6, 1.6, 16.0)));
                if hello {
                    s.send_plugin(p, FX_CHANNEL, &[FX_DRY]);
                }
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
        // звук: старым клиентам — ванильный всем в 128; с HELLO — свой стрелку (1-е лицо), остальным 3-е лицо
        for q in s.players() {
            let Some(qp) = s.player_pos(q) else { continue };
            if qp.world != pos.world {
                continue;
            }
            let d2 = (qp.x - eye[0]).powi(2) + (qp.y - eye[1]).powi(2) + (qp.z - eye[2]).powi(2);
            if st.ps.get(&q).is_some_and(|x| x.hello) {
                if d2 <= g.fx.shoot_range * g.fx.shoot_range {
                    let n = if q == p { &g.fx.shoot } else { &g.fx.shoot_3p };
                    s.play_sound_to(q, eye[0], eye[1], eye[2], n, g.fx.shoot_volume, 1.0);
                }
            } else if d2 <= 128.0 * 128.0 {
                s.play_sound_to(q, eye[0], eye[1], eye[2], &g.sounds.shoot, 4.0, 1.0);
            }
        }
        let mut fx = FxCtx::new(s, st);
        let mut shotpk = vec![FX_SHOT];
        shotpk.extend_from_slice(&p.to_be_bytes());
        shotpk.push(g.fx.id);
        for l in fx.hello.iter().filter(|l| l.pos.world == pos.world) {
            if (l.pos.x - eye[0]).powi(2) + (l.pos.y - eye[1]).powi(2) + (l.pos.z - eye[2]).powi(2) <= FX_RANGE * FX_RANGE {
                s.send_plugin(l.p, FX_CHANNEL, &shotpk);
            }
        }
        let name = s.player_name(p).unwrap_or_default();
        st.bullet_seq = st.bullet_seq.wrapping_add(1);
        let mut shot = Shot { id: st.bullet_seq, world: pos.world, shooter: p, shooter_name: name, gun: key, pos: eye, vel: v, dist: 0.0, ticks: 0, pierce: g.bullet.pierce.max(1), hit: vec![], seg: None };
        // первый отрезок — сразу (в упор попадание без задержки тика)
        let alive = step_shot(s, &st.cfg, &mut shot, &mut fx);
        send_bullet(s, &fx, &shot);
        fx.done(st);
        if alive {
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
            if st.ps.get(&p).is_some_and(|x| x.hello) {
                s.send_plugin(p, FX_CHANNEL, &[FX_DRY]);
            } else {
                let an = st.cfg.ammo.get(&g.ammo).map_or(g.ammo.clone(), |a| a.name.clone());
                s.action_bar(p, &format!("§cНет патронов {an}"));
            }
            return true;
        }
        let empty = it.damage <= 0;
        let r = if empty { g.reload_empty } else { g.reload_tactical };
        let ps = st.ps.entry(p).or_default();
        ps.reload = Some(ReloadState {
            slot,
            gun: key.clone(),
            empty,
            feed_at: t + Duration::from_secs_f64(r.feed),
            done_at: t + Duration::from_secs_f64(r.cooldown.max(r.feed)),
            fed: false,
        });
        ps.pressed = false;
        ps.right_until = None;
        ps.bar_tick = 0;
        // клиентам с HELLO — звуки TACZ по времени анимации (играет тик), старым — один ванильный сразу
        let seq = if empty { &g.fx.reload_empty } else { &g.fx.reload_tactical };
        ps.sfx = seq.iter().map(|(at, n)| (t + Duration::from_secs_f64(at.max(0.0)), n.clone())).collect();
        if let Some(pos) = s.player_pos(p) {
            let snd = if empty { &g.sounds.reload_empty } else { &g.sounds.reload_tactical };
            emit(s, st, pos.world, [pos.x, pos.y + 1.0, pos.z], None, Some((snd, 0.8, 0.8, 24.0)));
        }
        send_state(s, st, p, &key, &g, false);
        play_sfx(s, st, p);
        true
    }

    fn switch_mode(&self, s: &Server, st: &mut St, p: Player) {
        let Some((_, it, _)) = held(s, p) else { return };
        let Some((key, g)) = st.gun_by_item(it.id) else { return };
        let cur = st.mode(p, &key, &g);
        let i = g.modes.iter().position(|m| *m == cur).unwrap_or(0);
        let next = g.modes.get((i + 1) % g.modes.len().max(1)).copied().unwrap_or(cur);
        let ps = st.ps.entry(p).or_default();
        ps.modes.insert(key.clone(), next);
        ps.bar_tick = 0;
        if ps.hello && next != cur {
            if let Some(pos) = s.player_pos(p) {
                emit(s, st, pos.world, [pos.x, pos.y + 1.0, pos.z], Some((&g.fx.fire_select, 0.6, 1.0, 8.0)), None);
            }
        }
        send_state(s, st, p, &key, &g, false);
    }

    /// Тик (20 в секунду): автоогонь, перезарядка, доставание, пули, строка над хотбаром.
    fn tick(&self, s: &Server) {
        let mut g = self.st.lock().unwrap();
        let Some(st) = g.as_mut() else { return };
        let online = s.players();
        st.ps.retain(|p, _| online.contains(p));
        st.tick_dmg.clear();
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
                ps.sfx.clear();
                ps.pressed = false;
                ps.right_until = None;
                ps.bar_tick = 0;
                ps.sent_state = None;
                if let (Some((_, gn)), Some(pos)) = (&gun, pos) {
                    ps.draw_until = Some(t + Duration::from_secs_f64(gn.draw));
                    emit(s, st, pos.world, [pos.x, pos.y + 1.0, pos.z], Some((&gn.fx.draw, 0.8, 1.0, 16.0)), Some((&gn.sounds.draw, 0.5, 1.2, 16.0)));
                }
            }
            let Some((key, gn)) = gun else { continue };
            let ps = st.ps.entry(p).or_default();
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
            play_sfx(s, st, p);
            // STATE клиенту с HELLO: при взятии в руку (sent_state сброшен) и при любом изменении
            send_state(s, st, p, &key, &gn, false);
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
            if ps.bar_tick == 0 && !ps.hello {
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
        // пули: отрезок за тик + BULLET клиентам с HELLO
        let cfg = st.cfg.clone();
        let mut fx = FxCtx::new(s, st);
        st.shots.retain_mut(|sh| {
            let alive = step_shot(s, &cfg, sh, &mut fx);
            send_bullet(s, &fx, sh);
            alive
        });
        fx.done(st);
    }
}

/// Один тик полёта пули: отрезок (в sh.seg — для BULLET), попадания, гравитация. false — пуля закончилась.
fn step_shot(s: &Server, cfg: &Cfg, sh: &mut Shot, fx: &mut FxCtx) -> bool {
    sh.seg = None;
    let Some(g) = cfg.guns.get(&sh.gun) else { return false };
    if sh.ticks >= g.bullet.life_ticks {
        return false;
    }
    sh.ticks += 1;
    let len = (sh.vel[0].powi(2) + sh.vel[1].powi(2) + sh.vel[2].powi(2)).sqrt();
    if len < 1e-6 {
        return false;
    }
    let start = sh.pos;
    let mut flags = 0u8;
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
                // «Хамелеон»: что значит попадание, решает режим — урона нет
                let claimed = s.report_hit(sh.shooter, &h);
                // мирная зона у любого из двоих: пуля попала, урона нет
                let peace = !claimed && (s.zone_bits(sh.shooter) & zone::NO_PVP | s.zone_bits(h.player) & (zone::NO_PVP | zone::GOD)) != 0;
                if peace {
                    s.action_bar(sh.shooter, "§eЗдесь нельзя ранить игроков");
                }
                let claimed = claimed || peace;
                let dist = sh.dist + (len - left) + h.dist;
                let dmg = g.damage_at(dist) * if h.head { g.head } else { 1.0 };
                let why = format!("застрелен игроком {} ({}{})", sh.shooter_name, g.name, if h.head { ", в голову" } else { "" });
                // «убил»: урон ядро применит позже — считаем по здоровью цели и урону этого тика
                let killed = !claimed && s.player_info(h.player).is_some_and(|i| {
                    let before = fx.dmg.get(&h.player).copied().unwrap_or(0.0);
                    (i.gamemode == 0 || i.gamemode == 2) && i.health > before && i.health - before <= dmg
                });
                if !claimed && s.damage_player(h.player, dmg, &why) {
                    *fx.dmg.entry(h.player).or_default() += dmg;
                }
                if fx.is_hello(sh.shooter) {
                    s.send_plugin(sh.shooter, FX_CHANNEL, &[FX_HIT, h.head as u8, killed as u8]);
                } else if let Some(sp) = s.player_pos(sh.shooter) {
                    s.play_sound(sp.world, sp.x, sp.y + 1.0, sp.z, &g.sounds.hit, 0.6, if h.head { 1.3 } else { 1.0 }, 2.0);
                }
                flags |= SEG_PLAYER;
                sh.hit.push(h.player);
                sh.pierce = sh.pierce.saturating_sub(1);
                if sh.pierce == 0 {
                    sh.seg = Some((start, [h.x, h.y, h.z], flags | SEG_END));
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
                s.report_hit(sh.shooter, &h);
                s.play_sound(sh.world, h.x, h.y, h.z, &g.sounds.hit_block, 0.4, 1.4, 24.0);
                sh.seg = Some((start, [h.x, h.y, h.z], flags | SEG_BLOCK | SEG_END));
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
    let last = sh.ticks >= g.bullet.life_ticks;
    sh.seg = Some((start, sh.pos, flags | if last { SEG_END } else { 0 }));
    !last
}

impl Module for Tacz {
    fn enable(&self, s: &Server) {
        s.register_command("gun", "оружие: /gun give|ammo|mode|reload|list");
        let cfg = load_cfg(s);
        s.log(&format!("оружие: {}", cfg.guns.values().map(|g| format!("{} (предмет {})", g.name, g.item)).collect::<Vec<_>>().join(", ")));
        // после перезагрузки модуля — вернуть «HELLO» игрокам, которые его уже присылали (см. hello_path)
        let mut ps: HashMap<Player, Ps> = HashMap::new();
        for name in take_hello(&hello_path(), HELLO_KEEP) {
            if let Some(p) = s.find_player(&name) {
                ps.entry(p).or_default().hello = true;
            }
        }
        if !ps.is_empty() {
            s.log(&format!("после перезагрузки: клиентов с поддержкой оружия {}", ps.len()));
        }
        *self.st.lock().unwrap() = Some(St { cfg, ps, shots: Vec::new(), rng: seed(), bullet_seq: 0, tick_dmg: HashMap::new() });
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

    fn disable(&self, s: &Server) {
        self.stop.store(true, Ordering::SeqCst);
        if let Some(h) = self.th.lock().unwrap().take() {
            let _ = h.join();
        }
        // кто с HELLO — запомнить на время перезагрузки модуля (имена берём уже без замка)
        let hello: Vec<Player> = match self.st.lock() {
            Ok(mut g) => g.take().map(|st| st.ps.iter().filter(|(_, x)| x.hello).map(|(p, _)| *p).collect()).unwrap_or_default(),
            Err(e) => {
                *e.into_inner() = None;
                Vec::new()
            }
        };
        let names: Vec<String> = hello.into_iter().filter_map(|p| s.player_name(p)).collect();
        save_hello(&hello_path(), &names);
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
        if st.ps.get(&p).is_some_and(|x| x.hello) {
            // клиент с поддержкой стреляет каналом MC189|Gun: ПКМ (0x08) забираем и ничего не делаем, Q — обычный выброс
            return kind == use_kind::RIGHT;
        }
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
            x if x == GunAction::Hello as u8 => {
                let ps = st.ps.entry(p).or_default();
                ps.hello = true;
                ps.sent_state = None; // STATE заново (тик пришлёт, если в руке оружие)
            }
            _ => {}
        }
        // прицел/режим — STATE сразу, не дожидаясь тика
        if let Some((_, it, _)) = held(s, p) {
            if let Some((key, g)) = st.gun_by_item(it.id) {
                send_state(s, st, p, &key, &g, false);
            }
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

module!(Tacz, "tacz189", "0.2.0");

#[cfg(test)]
mod tests {
    /// Список «с HELLO» переживает перезагрузку модуля: записали → прочитали один раз; старый файл не учитывается.
    #[test]
    fn hello_survives_module_reload() {
        let dir = std::env::temp_dir().join(format!("tacz189-hello-{}-{:?}", std::process::id(), std::thread::current().id()));
        let _ = std::fs::remove_dir_all(&dir);
        let path = dir.join("tacz189").join("hello.reload");
        save_hello(&path, &["Alice".to_string(), "Bob_2".to_string()]);
        assert_eq!(take_hello(&path, super::HELLO_KEEP), vec!["Alice".to_string(), "Bob_2".to_string()]);
        assert!(!path.exists(), "файл читается один раз");
        assert!(take_hello(&path, super::HELLO_KEEP).is_empty());
        // пустой список не оставляет файла
        save_hello(&path, &[]);
        assert!(!path.exists());
        // «старый» файл (сервер перезапускался) — не учитывать, но убрать
        save_hello(&path, &["Alice".to_string()]);
        assert!(take_hello(&path, std::time::Duration::ZERO).is_empty());
        assert!(!path.exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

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
    fn fx_sounds_exist_in_pack() {
        // звуки, которые сервер шлёт клиентам с HELLO, есть в sounds.json загрузчика (домен tacz189)
        let pack: serde_json::Value = serde_json::from_str(include_str!("../../../loader/res/assets/tacz189/sounds.json")).unwrap();
        let c: Cfg = serde_json::from_str(DEFAULT_CFG).unwrap();
        let fx = &c.guns["ak47"].fx;
        let mut names = vec![&fx.shoot, &fx.shoot_3p, &fx.dry, &fx.draw, &fx.fire_select];
        names.extend(fx.reload_tactical.iter().chain(&fx.reload_empty).map(|x| &x.1));
        for n in names {
            let k = n.strip_prefix("tacz189:").unwrap_or_else(|| panic!("{n}: не tacz189:"));
            assert!(pack.get(k).is_some(), "{k} нет в sounds.json");
        }
        assert_eq!(fx.reload_tactical[0], (0.0, "tacz189:ak47.reload_tactical".to_string()));
        assert_eq!(fx.reload_empty[0].1, "tacz189:ak47.reload_empty");
    }

    #[test]
    fn segment_distance() {
        let (a, b) = ([0.0, 0.0, 0.0], [10.0, 0.0, 0.0]);
        assert!((seg_dist2([5.0, 3.0, 0.0], a, b) - 9.0).abs() < 1e-9);
        assert!((seg_dist2([-4.0, 0.0, 3.0], a, b) - 25.0).abs() < 1e-9);
        assert!((seg_dist2([1.0, 1.0, 1.0], a, a) - 3.0).abs() < 1e-9);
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
