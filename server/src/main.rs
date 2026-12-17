//! Сервер Minecraft 1.8.9 (протокол 47) на Rust. Ванильная логика пишется своя.
//!
//! Переменные окружения:
//!   MC189_ADDR  — адрес, по умолчанию 0.0.0.0:25565
//!   MC189_WORLD — папка мира, по умолчанию ./world
//!   MC189_MOTD  — описание в списке серверов

mod accounts;
mod admin;
mod assets;
mod bbmesh;
mod blocks;
mod build;
mod builder;
mod craft;
mod drill;
mod drops;
mod dual;
mod furnace;
mod chest;
mod clientmods;
mod signs;
mod heads;
mod http;
mod locks;
mod bridge;
mod repair;
mod hands;
mod inventory;
mod items;
mod lobby;
mod mining;
mod mode;
mod modes;
mod edit;
mod editor;
mod modules;
mod navpoints;
mod perms;
mod planet_transit;
mod placing;
mod planet_world;
mod proto;
mod rig;
mod shipmods;
mod ships;
mod skills;
mod space;
mod space_legacy;
mod planets_migrate;
mod space_ruins;
mod ruins;
mod space_towers;
mod stream;
mod towers;
mod turn;
#[cfg(test)]
mod space_guard;
#[cfg(test)]
mod space_rocks_guard;
mod survival;
mod ui;
mod world;
mod wrap;
mod zone;

use anyhow::{bail, Context, Result};
use proto::*;
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicI32, AtomicI64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::{AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::mpsc::{unbounded_channel, UnboundedSender};
use world::*;

const THRESHOLD: usize = 256;
const VIEW: i32 = 8;
const MAX_PLAYERS: usize = 100;

/// Уровень zlib для тел рельефа (MC189|Col/Sec высокого клиента): MC189_ZLIB_BODY, по умолчанию 6 — на ~40 % меньше
/// байт, чем fast (1), при ~3× CPU; сжатие идёт на потоке писателя, вне замков (docs/FAST-START.md Б2).
fn body_zlib_level() -> u32 {
    static L: std::sync::OnceLock<u32> = std::sync::OnceLock::new();
    *L.get_or_init(|| std::env::var("MC189_ZLIB_BODY").ok().and_then(|v| v.parse().ok()).unwrap_or(6).min(9))
}

/// Сколько тел сразу можно сжимать дорогим уровнем на весь сервер: MC189_ZLIB_BODY_SLOTS, по умолчанию половина ядер
/// (не меньше 1). Сверх — уровень 1, как до Б2: вход открыт всем (ник регистрируется сам), и поток переподключений
/// не должен съесть больше этой доли процессора — лишняя цена уровня 6 ограничена, остальное как раньше.
fn body_zlib_slots() -> usize {
    static N: std::sync::OnceLock<usize> = std::sync::OnceLock::new();
    *N.get_or_init(|| {
        std::env::var("MC189_ZLIB_BODY_SLOTS")
            .ok()
            .and_then(|v| v.parse().ok())
            .unwrap_or_else(|| std::thread::available_parallelism().map_or(1, |n| n.get() / 2))
            .max(1)
    })
}

/// Занятые слоты дорогого сжатия (на весь сервер).
static ZLIB_BUSY: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

/// Слот дорогого сжатия; отпускается при удалении.
struct ZSlot(&'static std::sync::atomic::AtomicUsize);

impl Drop for ZSlot {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::AcqRel);
    }
}

/// Уровень для очередного тела: `want`, если есть свободный слот из `slots` (слот держать до конца сжатия), иначе 1.
fn body_level(want: u32, busy: &'static std::sync::atomic::AtomicUsize, slots: usize) -> (u32, Option<ZSlot>) {
    if want <= 1 {
        return (want, None);
    }
    if busy.fetch_add(1, Ordering::AcqRel) < slots {
        (want, Some(ZSlot(busy)))
    } else {
        busy.fetch_sub(1, Ordering::AcqRel);
        (1, None)
    }
}

enum Out {
    Pkt(Arc<Vec<u8>>),
    /// тело без сжатия (столбцы высокого клиента, stream.rs): сжимает писатель — вне замков мира и очереди;
    /// счётчик — байты тел в канале (поток досылки ждёт, пока их много: управляющие пакеты не стоят за рельефом)
    Body(Vec<u8>, Arc<std::sync::atomic::AtomicUsize>),
    Close,
}

struct Player {
    name: String,
    uuid: [u8; 16],
    x: f64,
    y: f64,
    z: f64,
    yaw: f32,
    pitch: f32,
    gamemode: u8,
    hobuild: bool,
    sneaking: bool,
    /// низ окна клиента: мировой Y = клиентский Y + wy
    wy: i32,
    /// каким столбцам недавно слали рельеф (одиночный блок его обогнал бы)
    recent: Arc<stream::Recent>,
    /// клиент высокого мира (окно TALL_H, секции нашими пакетами)
    tall: bool,
    /// мир: 0 — земля, 1 — космос
    wid: usize,
    /// высота окна клиента в блоках (256 у обычного)
    ch: i32,
    /// скин и плащ из лаунчера: готовое сообщение MC189|Skin для рассылки
    skin: Option<Vec<u8>>,
    /// временный скин от модуля (ABI 5, «Хамелеон»): виден всем вместо своего, пока модуль не вернёт
    skin_override: Option<Vec<u8>>,
    /// ник над головой скрыт (модуль, ABI 5): игрок в команде NAMETAG_TEAM у всех
    nametag_hidden: bool,
    /// вид ника от модуля ролей (ABI 12): чат, Tab, над головой
    style: perms::Style,
    /// своя рамка для пуль от модуля (ABI 6): коробки от ног; пусто — обычная
    hitbox: Vec<[f64; 6]>,
    /// что действует в зоне, где он стоит (ABI 13, zone.rs)
    zone_fx: Arc<zone::Zone>,
    /// точки выделения редактора мира — копия для модулей (ABI 13)
    sel: [Option<[i32; 3]>; 2],
    /// бессмертие от модуля (ABI 7): здоровье не опускается ниже 1
    immortal: bool,
    /// кредиты (валюта)
    credits: i64,
    /// копия инвентаря, ячейка в руке и здоровье (сохранение профиля, что видно на игроке другим)
    inv: inventory::Inv,
    held: usize,
    health: f32,
    /// какие части скина показывать (настройки клиента: плащ, куртка, рукава, штанины, шляпа) — метаданные 10
    parts: u8,
    /// дальность прорисовки клиента (для рассылки правок редактора)
    vd: i32,
    /// навыки: опыт, посещённые точки, счётчики (skills.rs)
    skills: skills::Data,
    /// мир построек: куда вернуться и с чем; свой креативный инвентарь (build.rs)
    back: Option<accounts::Back>,
    build_inv: Option<inventory::Inv>,
    /// клиент принимает свои предметы (прислал MC189|ItemsHave) — ему же /item reload
    items: bool,
    /// действия модулей для соединения этого игрока (урон, запись ячеек) — modules::Pending
    pending: Vec<modules::Pending>,
    /// закреплённые предметы хотбара (locks.rs): что задал модуль
    locks: Arc<Vec<locks::Lock>>,
    /// заражённая зона башни ИИ: тикер towers.rs пишет, соединение читает без замка players
    zone: Arc<towers::ZoneCell>,
    tx: UnboundedSender<Out>,
}

const EARTH: usize = 0;
fn build_reach(pos: (f64, f64, f64), target: (i32, i32, i32)) -> bool {
    let (dx, dy, dz) = (target.0 as f64 + 0.5 - pos.0, target.1 as f64 + 0.5 - (pos.1 + 1.62), target.2 as f64 + 0.5 - pos.2);
    dx * dx + dy * dy + dz * dz <= 100.0 * 100.0
}

#[cfg(test)]
mod zlib_slot_tests {
    use super::{body_level, Ordering};
    use std::sync::atomic::AtomicUsize;

    #[test]
    fn expensive_level_only_in_free_slots() {
        static BUSY: AtomicUsize = AtomicUsize::new(0);
        let (l1, s1) = body_level(6, &BUSY, 2);
        let (l2, s2) = body_level(6, &BUSY, 2);
        assert_eq!((l1, l2), (6, 6));
        // слоты заняты — уровень 1, счётчик не растёт
        let (l3, s3) = body_level(6, &BUSY, 2);
        assert_eq!(l3, 1);
        assert!(s3.is_none());
        assert_eq!(BUSY.load(Ordering::Relaxed), 2);
        drop(s1);
        assert_eq!(body_level(6, &BUSY, 2).0, 6); // слот освободился (и сразу отпущен)
        drop(s2);
        assert_eq!(BUSY.load(Ordering::Relaxed), 0);
        // уровень 1 настроен — слоты не нужны
        let (l, s) = body_level(1, &BUSY, 2);
        assert_eq!(l, 1);
        assert!(s.is_none());
        assert_eq!(BUSY.load(Ordering::Relaxed), 0);
    }
}

#[cfg(test)]
mod hobuild_tests {
    use super::build_reach;
    #[test]
    fn distance_calculation_respects_limits() {
        let p = (0.5, 64.0, 0.5);
        assert!(build_reach(p, (99, 65, 0)));
        assert!(!build_reach(p, (101, 65, 0)));
        assert!(!build_reach((f64::NAN, 64.0, 0.0), (0, 65, 0)));
    }
}
const SPACE: usize = 1;
/// мир построек (build.rs): плоский пол, небо космоса, только операторы
pub const BUILD: usize = 2;

/// Номер мира для клиента (MC189|World): мир построек клиент рисует как космос (небо, свет солнца).
/// Миры планет — 100 + ранг (старый клиент: «не космос», ванильное небо; новый знает планету, docs/PLANETS-V3.md A.4).
fn client_world(wid: usize) -> i32 {
    if wid == BUILD {
        SPACE as i32
    } else if let Some(r) = planet_world::planet_of(wid) {
        100 + r as i32
    } else {
        wid as i32
    }
}

/// Небо космоса (время стоит) — в космосе и в мире построек. В режиме sao — никогда (обычные день и ночь).
fn space_sky(wid: usize) -> bool {
    !mode::sao() && (wid == SPACE || wid == BUILD)
}

/// Тело MC189|World: в space — ровно `i32 мир` (4 байта, как раньше); в sao — ещё `i32 флаги`
/// (бит 0 — «настоящий свет неба», клиент считает тени сам; docs/SAO-MODE.md §5; бит 1 — лобби: без теней от блоков).
fn world_msg(wid: usize) -> Vec<u8> {
    let mut b = Buf::packet(0x3F);
    b.string("MC189|World").i32(client_world(wid));
    if mode::sao() {
        b.i32(if bridge::is_lobby() { 1 | 2 } else { 1 });
    }
    b.take()
}

/// Команды космоса, выключенные в режиме sao (docs/SAO-MODE.md §4).
/// Метка выпуска загрузчика в MC189|Hi после версии и дальности: i32 длина + UTF-8 (старый клиент её не шлёт).
fn hi_build(r: &mut proto::Reader) -> Option<String> {
    if r.remaining() < 4 {
        return None;
    }
    let n = r.i32().ok()?;
    if !(1..=64).contains(&n) || r.remaining() < n as usize {
        return None;
    }
    let b = r.bytes(n as usize).ok()?;
    String::from_utf8(b.to_vec()).ok().filter(|s| s.chars().all(|c| c.is_ascii_graphic()))
}

fn sao_off_command(c: &str) -> bool {
    matches!(c, "ship" | "nav" | "hangar" | "ruin" | "ruins" | "tower" | "towers" | "rock" | "planet" | "space" | "earth" | "build" | "bench")
}

const SAO_OFF_MSG: &str = "§cНедоступно в этом режиме";

/// Высота окна у клиента высокого мира (128 секций).
const TALL_H: i32 = 2048;

/// Окно высотой h вокруг высоты y (кратно 16, внутри мира).
fn window_for_h(y: f64, h: i32) -> i32 {
    let base = ((y.floor() as i32 - h / 2) >> 4) << 4;
    base.clamp(MIN_Y, MAX_Y + 1 - h)
}

/// Окно 256 блоков вокруг высоты y (кратно 16, внутри мира).
fn window_for(y: f64) -> i32 {
    let base = ((y.floor() as i32 - 128) >> 4) << 4;
    base.clamp(MIN_Y, MAX_Y + 1 - 256)
}

struct Shared {
    /// 0 — земля, 1 — космос
    worlds: Vec<Mutex<World>>,
    players: Mutex<HashMap<i32, Player>>,
    next_eid: AtomicI32,
    ticks: AtomicI64,
    motd: String,
    perms: Mutex<perms::Perms>,
    ships: Mutex<ships::Ships>,
    accounts: Mutex<accounts::Accounts>,
    /// предметы на земле: eid → предмет (survival.rs)
    drops: Mutex<HashMap<i32, drops::Drop>>,
    /// позиции поставленных игроками блоков (за них нет опыта навыков) — skills.rs
    placed: Mutex<skills::Placed>,
    /// печи (furnace.rs): содержимое и ход плавки по координатам
    furn: Mutex<furnace::Furnaces>,
    /// сундуки (chest.rs): содержимое по координатам
    chests: Mutex<chest::Chests>,
    /// тексты табличек 26.3 (signs.rs)
    signs: Mutex<signs::Signs>,
    /// головы-блоки с картинкой (heads.rs)
    skulls: Mutex<heads::Skulls>,
    /// башни ИИ (towers.rs): места миров планет, зоны, прочность. Под этим замком — никаких других
    towers: Mutex<towers::Towers>,
}

fn framed(body: &[u8]) -> Arc<Vec<u8>> {
    Arc::new(frame(body, Some(THRESHOLD)))
}

fn send(tx: &UnboundedSender<Out>, body: Vec<u8>) {
    let _ = tx.send(Out::Pkt(framed(&body)));
}

/// Ломается сразу (прочность 0): клиент в выживании шлёт только «начал копать».
fn instant_break(b: BlockState) -> bool {
    let id = b >> 4;
    matches!(id, 6 | 31 | 32 | 37..=40 | 50 | 51 | 55 | 59 | 75 | 76 | 83 | 93 | 94 | 104 | 105 | 115 | 131 | 132 | 140..=142 | 149 | 150 | 175)
        || blocks::get(id).is_some_and(|d| matches!(d.kind, blocks::Kind::Plant | blocks::Kind::Tall | blocks::Kind::Torch))
}

/// Ники тест-бота (mc189-bot): у них нет профиля — всегда появляются на земле, как раньше, и не сохраняются.
fn is_test_bot(name: &str) -> bool {
    matches!(name, "BotA" | "BotB" | "BotC" | "BotE" | "BotFix" | "BotN" | "BotS" | "BotT" | "BotV" | "BotW")
}

/// Профиль из того, что знает сервер об игроке (мировые координаты).
fn profile_of(p: &Player) -> accounts::Profile {
    // мир планеты замкнут: в профиль — координаты в [0, W)
    let (x, z) = match planet_world::wrap_of(p.wid) {
        Some(w) => (p.x.rem_euclid(w as f64), p.z.rem_euclid(w as f64)),
        None => (p.x, p.z),
    };
    accounts::Profile {
        wid: p.wid,
        x,
        y: p.y,
        z,
        yaw: p.yaw,
        pitch: p.pitch,
        gamemode: p.gamemode,
        credits: p.credits,
        health: p.health,
        inv: p.inv.clone(),
        skills: p.skills.xp.clone(),
        visited: p.skills.visited.clone(),
        back: p.back.clone(),
        build_inv: p.build_inv.clone(),
    }
}

/// Станция-хаб: точка появления новичков, после смерти и при падении из мира.
fn hub() -> (usize, f64, f64, f64, f32) {
    if mode::sao() {
        // sao: единственный мир — плоский мир 0; хаб в другом мире (чужой spawn.json) — точка появления по умолчанию
        let h = accounts::hub((EARTH, SPAWN.0, SPAWN.1, SPAWN.2));
        return if h.0 == EARTH { h } else { (EARTH, SPAWN.0, SPAWN.1, SPAWN.2, 0.0) };
    }
    let h = accounts::hub((SPACE, SPACE_SPAWN.0, SPACE_SPAWN.1, SPACE_SPAWN.2));
    // хаб в мире построек (старый spawn.json, правка руками) — не пускать туда всех: станция по умолчанию
    if h.0 == BUILD { (SPACE, SPACE_SPAWN.0, SPACE_SPAWN.1, SPACE_SPAWN.2, 0.0) } else { h }
}

/// Название мира для сообщений.
pub fn world_name(wid: usize) -> &'static str {
    if mode::sao() && (wid == EARTH || wid >= world::MAP0) {
        return if wid == EARTH { "мир" } else { "карта" };
    }
    match wid {
        SPACE => "космос",
        BUILD => "мир построек",
        w if planet_world::planet_of(w).is_some() => planet_world::title(planet_world::planet_of(w).unwrap()),
        _ => "земля",
    }
}

impl Shared {
    /// Где игроки: (eid, мир, низ окна клиента, x, z, канал) — для рассылок по месту (таблички).
    fn player_eyes(&self) -> Vec<(i32, usize, i32, f64, f64, UnboundedSender<Out>)> {
        self.players.lock().unwrap().iter().map(|(id, p)| (*id, p.wid, p.wy, p.x, p.z, p.tx.clone())).collect()
    }

    fn save_profiles(&self) {
        let ps: Vec<(String, accounts::Profile)> =
            self.players.lock().unwrap().values().filter(|p| !is_test_bot(&p.name)).map(|p| (p.name.clone(), profile_of(p))).collect();
        for (n, p) in ps {
            accounts::save_profile(&n, &p);
        }
    }

    fn broadcast(&self, body: Vec<u8>, except: Option<i32>) {
        let f = framed(&body);
        for (id, p) in self.players.lock().unwrap().iter() {
            if Some(*id) != except {
                let _ = p.tx.send(Out::Pkt(f.clone()));
            }
        }
    }
    /// Рассылка с пакетом под каждого получателя (у каждого своё окно по высоте).
    /// Рассылка только игрокам этого мира.
    fn broadcast_world(&self, wid: usize, body: Vec<u8>, except: Option<i32>) {
        let f = framed(&body);
        for (id, p) in self.players.lock().unwrap().iter() {
            if Some(*id) != except && p.wid == wid {
                let _ = p.tx.send(Out::Pkt(f.clone()));
            }
        }
    }

    fn broadcast_with(&self, except: Option<i32>, f: impl Fn(&Player) -> Option<Vec<u8>>) {
        for (id, p) in self.players.lock().unwrap().iter() {
            if Some(*id) != except {
                if let Some(b) = f(p) {
                    send(&p.tx, b);
                }
            }
        }
    }

    /// Сообщение одному игроку по нику (если онлайн).
    fn tell(&self, name: &str, text: &str) {
        if let Some(p) = self.players.lock().unwrap().values().find(|p| p.name.eq_ignore_ascii_case(name)) {
            send(&p.tx, chat_packet(&chat_json(text), 0));
        }
    }

    /// Вход или выход игрока: сообщение — обычное или от модуля ролей («-» — молча, только в журнал).
    fn greet(&self, name: &str, join: bool) {
        let s = self.perms.lock().unwrap().style(name);
        let own = if join { s.join } else { s.quit };
        match own.as_str() {
            "" => self.broadcast_chat(&format!("§e{name} {}", if join { "зашёл на сервер" } else { "вышел" })),
            "-" => println!("[чат] {name} {}", if join { "зашёл (молча)" } else { "вышел (молча)" }),
            t => self.broadcast_chat(t),
        }
    }

    /// Сообщение игрока: кому регион не даёт видеть чат (receive-chat), тот его не получит.
    fn player_chat(&self, from: i32, text: &str) {
        println!("[чат] {text}");
        let f = framed(&chat_packet(&chat_json(text), 0));
        for (id, p) in self.players.lock().unwrap().iter() {
            if *id == from || !p.zone_fx.has(mc189_module_api::zone::DEAF) {
                let _ = p.tx.send(Out::Pkt(f.clone()));
            }
        }
    }

    fn broadcast_chat(&self, text: &str) {
        println!("[чат] {text}");
        self.broadcast(chat_packet(&chat_json(text), 0), None);
    }
}

// ---------- пакеты сервер → клиент ----------

fn chat_packet(json: &str, pos: i8) -> Vec<u8> {
    Buf::packet(0x02).string(json).i8(pos).take()
}

fn block_change(x: i32, y: i32, z: i32, b: BlockState) -> Vec<u8> {
    Buf::packet(0x23).position(x, y, z).varint(b as i32).take()
}

fn player_list_add(p: &Player) -> Vec<u8> {
    let mut b = Buf::packet(0x38);
    b.varint(0).varint(1).uuid(&p.uuid).string(&p.name).varint(0).varint(p.gamemode as i32).varint(0);
    tab_name(&mut b, &p.style);
    b.take()
}

/// Имя в списке игроков: есть ли своё и какое.
fn tab_name(b: &mut Buf, s: &perms::Style) {
    b.bool(!s.tab.is_empty());
    if !s.tab.is_empty() {
        b.string(&chat_json(&s.tab));
    }
}

fn player_list_name(p: &Player) -> Vec<u8> {
    let mut b = Buf::packet(0x38);
    b.varint(3).varint(1).uuid(&p.uuid);
    tab_name(&mut b, &p.style);
    b.take()
}

/// Команда с видом ника (docs/ROLES.md §5): у каждого своя — приставка над головой и место в Tab (клиент сортирует по названию команды).
/// None — модуля ролей нет. При нём команда у каждого: без неё клиент ставит игрока в Tab выше всех.
fn role_team(name: &str, s: &perms::Style) -> Option<String> {
    if *s == perms::Style::default() {
        return None;
    }
    let h = name.to_lowercase().bytes().fold(0x811C_9DC5u32, |h, b| (h ^ b as u32).wrapping_mul(0x0100_0193));
    Some(format!("r{:03}{h:08x}", s.order))
}

/// Показать вид ника. Команда с таким названием у клиента могла остаться от другого режима (создание тогда не сработает) — поэтому следом
/// правка и ник ещё раз. Скрытый ник (nametag) остаётся в своей команде.
fn role_show(name: &str, hidden: bool, s: &perms::Style) -> Vec<Vec<u8>> {
    let Some(t) = role_team(name, s) else { return Vec::new() };
    let mut out = Vec::new();
    for mode in [0, 2] {
        let mut b = Buf::packet(0x3E);
        b.string(&t).u8(mode).string(&t).string(&s.pre).string(&s.suf).u8(1).string("always").u8(15);
        if mode == 0 {
            b.varint(0);
        }
        out.push(b.take());
    }
    if !hidden {
        out.push(Buf::packet(0x3E).string(&t).u8(3).varint(1).string(name).take());
    }
    out
}

/// Модуль ролей прислал новое: у кого вид ника изменился — показать всем.
pub fn restyle(sh: &Shared) {
    let roles = sh.perms.lock().unwrap().roles();
    let mut out: Vec<Vec<u8>> = Vec::new();
    for p in sh.players.lock().unwrap().values_mut() {
        let now = roles.as_ref().map(|r| r.role(&p.name).style.clone()).unwrap_or_default();
        if now == p.style {
            continue;
        }
        let (was, team) = (role_team(&p.name, &p.style), role_team(&p.name, &now));
        let tab = p.style.tab != now.tab;
        p.style = now;
        if was != team {
            if let Some(w) = was {
                out.push(Buf::packet(0x3E).string(&w).u8(1).take());
            }
        }
        out.extend(role_show(&p.name, p.nametag_hidden, &p.style));
        if tab {
            out.push(player_list_name(p));
        }
    }
    for b in out {
        sh.broadcast(b, None);
    }
}

fn player_list_gamemode(p: &Player) -> Vec<u8> {
    Buf::packet(0x38).varint(1).varint(1).uuid(&p.uuid).varint(p.gamemode as i32).take()
}

fn player_list_remove(uuid: &[u8; 16]) -> Vec<u8> {
    Buf::packet(0x38).varint(4).varint(1).uuid(uuid).take()
}

/// Кадр зрителя: как мировые координаты переводятся в координаты его клиента (docs/PLANETS-V3.md B.2).
/// wy — низ окна высоты (клиентский Y = мировой − wy); dx, dz — сдвиг к ближайшему образу в замкнутом мире
/// (клиентский X = мировой + dx). В незамкнутых мирах dx = dz = 0. Кадр строится на пару «зритель — точка»
/// (`Player::view`, `Frame::view`), а не на одного зрителя: у каждой точки свой ближайший образ.
/// Построители пакетов берут Frame, а не голый wy: новое место рассылки нельзя написать без сдвига образа.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Frame {
    pub wy: i32,
    pub dx: i32,
    pub dz: i32,
}

impl Frame {
    /// Кадр без сдвига образа (мир не замкнут).
    pub fn flat(wy: i32) -> Self {
        Self { wy, dx: 0, dz: 0 }
    }
    /// Кадр зрителя (мир wid, окно wy, позиция vx, vz) для точки (px, pz): сдвиг к её ближайшему образу.
    pub fn view(wid: usize, wy: i32, vx: f64, vz: f64, px: f64, pz: f64) -> Self {
        Self { wy, dx: wrap::shift_i(wid, vx, px), dz: wrap::shift_i(wid, vz, pz) }
    }
    /// Блок (x, y, z) в координатах клиента зрителя: (x + dx, y − wy, z + dz).
    pub fn block(&self, x: i32, y: i32, z: i32) -> (i32, i32, i32) {
        (x.saturating_add(self.dx), y - self.wy, z.saturating_add(self.dz))
    }
    /// Номер столбца (чанка) в координатах клиента зрителя.
    pub fn chunk(&self, cx: i32, cz: i32) -> (i32, i32) {
        (cx.saturating_add(self.dx >> 4), cz.saturating_add(self.dz >> 4))
    }
    pub fn x(&self, x: f64) -> f64 {
        if self.dx == 0 { x } else { x + self.dx as f64 }
    }
    pub fn y(&self, y: f64) -> f64 {
        y - self.wy as f64
    }
    pub fn z(&self, z: f64) -> f64 {
        if self.dz == 0 { z } else { z + self.dz as f64 }
    }
}

impl Player {
    /// Кадр этого игрока как зрителя точки (x, z) его мира: окно по высоте и сдвиг к ближайшему образу.
    pub fn view(&self, x: f64, z: f64) -> Frame {
        Frame::view(self.wid, self.wy, self.x, self.z, x, z)
    }
    /// Кадр этого игрока для блока (x, z) — по центру блока.
    pub fn view_block(&self, x: i32, z: i32) -> Frame {
        self.view(x as f64 + 0.5, z as f64 + 0.5)
    }
}

fn spawn_player(eid: i32, p: &Player, f: Frame) -> Vec<u8> {
    let mut b = Buf::packet(0x0C);
    b.varint(eid)
        .uuid(&p.uuid)
        .i32(fixed(f.x(p.x)))
        .i32(fixed(f.y(p.y)))
        .i32(fixed(f.z(p.z)))
        .i8(angle(p.yaw))
        .i8(angle(p.pitch))
        .i16(0);
    // метаданные: 0 — флаги, 6 — здоровье; 0x7F — конец
    b.u8(0).u8(if p.sneaking { 0x02 } else { 0 });
    b.u8((3 << 5) | 6).f32(20.0);
    b.u8(10).u8(p.parts); // части скина: без них у всех игроков не видно второго слоя и плаща
    b.u8(0x7F);
    b.take()
}

fn teleport(eid: i32, p: &Player, f: Frame) -> Vec<u8> {
    Buf::packet(0x18)
        .varint(eid)
        .i32(fixed(f.x(p.x)))
        .i32(fixed(f.y(p.y)))
        .i32(fixed(f.z(p.z)))
        .i8(angle(p.yaw))
        .i8(angle(p.pitch))
        .bool(true)
        .take()
}

fn head_look(eid: i32, yaw: f32) -> Vec<u8> {
    Buf::packet(0x19).varint(eid).i8(angle(yaw)).take()
}

/// Метаданные 10 (байт): видимые части скина игрока — бит 0 плащ, 1 куртка, 2–3 рукава, 4–5 штанины, 6 шляпа.
fn parts_meta(eid: i32, parts: u8) -> Vec<u8> {
    Buf::packet(0x1C).varint(eid).u8(10).u8(parts).u8(0x7F).take()
}

fn sneak_meta(eid: i32, sneaking: bool) -> Vec<u8> {
    Buf::packet(0x1C).varint(eid).u8(0).u8(if sneaking { 0x02 } else { 0 }).u8(0x7F).take()
}

fn abilities(gamemode: u8) -> Vec<u8> {
    let flags = match gamemode {
        1 => 0x01 | 0x04 | 0x08,
        3 => 0x01 | 0x02 | 0x04,
        _ => 0,
    };
    Buf::packet(0x39).i8(flags).f32(0.05).f32(0.1).take()
}

fn position_look(x: f64, y: f64, z: f64, yaw: f32, pitch: f32) -> Vec<u8> {
    Buf::packet(0x08).f64(x).f64(y).f64(z).f32(yaw).f32(pitch).i8(0).take()
}

fn disconnect_play(text: &str) -> Vec<u8> {
    Buf::packet(0x40).string(&chat_json(text)).take()
}

// ---------- запуск ----------

#[tokio::main]
async fn main() -> Result<()> {
    if std::env::args().any(|a| a == "--rocks") {
        // для превью: самое густое место поля на оси X и глыбы вокруг (x y z r seed метеорит)
        let t = std::time::Instant::now();
        let best = (-60..=60).map(|i| (i as f64 * 3000.0, space::rocks_near(i as f64 * 3000.0, 0.0, 0.0, ROCKS_RADIUS, 4000).len()))
            .max_by_key(|e| e.1).unwrap();
        let rs = space::rocks_near(best.0, 0.0, 0.0, ROCKS_RADIUS, 4000);
        eprintln!("в среднем {:?} на точку", t.elapsed() / 122);
        println!("at {} 0 0 {}", best.0, rs.len());
        for r in rs {
            println!("{} {} {} {} {} {}", r.0, r.1, r.2, r.3, r.4 as i64, r.5 as u8);
        }
        return Ok(());
    }
    // перенос боевого мира на планеты v3 (docs/PLANETS-V3.md G): --planets-v3-migrate <папка мира> [--zone body|entry] [--apply]
    if std::env::args().any(|a| a == "--planets-v3-migrate") {
        let args: Vec<String> = std::env::args().collect();
        std::process::exit(planets_migrate::cli(&args));
    }
    if std::env::args().any(|a| a == "--space-info") {
        space::info();
        planet_world::info();
        return Ok(());
    }
    // превью планет без игры (docs/PLANETS-V2.md §5): --planet-preview <папка>
    if let Some(i) = std::env::args().position(|a| a == "--planet-preview") {
        let dir = std::env::args().nth(i + 1).unwrap_or_else(|| "planet-preview".into());
        planet_world::preview(std::path::Path::new(&dir))?;
        return Ok(());
    }
    // башни ИИ (docs/TOWERS-DRILL-5G.md §2.3): --tower-check <папка мира> (ничего не пишет), --tower-preview <папка>
    if let Some(i) = std::env::args().position(|a| a == "--tower-check") {
        let dir = std::env::args().nth(i + 1).unwrap_or_else(|| "world".into());
        std::process::exit(towers::check_cli(&dir));
    }
    if let Some(i) = std::env::args().position(|a| a == "--tower-preview") {
        let dir = std::env::args().nth(i + 1).unwrap_or_else(|| "tower-preview".into());
        space_towers::preview(std::path::Path::new(&dir))?;
        return Ok(());
    }
    // превью руин без игры (docs/RUINS-V1.md §2): --ruin-preview <папка>
    if let Some(i) = std::env::args().position(|a| a == "--ruin-preview") {
        let dir = std::env::args().nth(i + 1).unwrap_or_else(|| "ruin-preview".into());
        space_ruins::preview(std::path::Path::new(&dir))?;
        return Ok(());
    }
    // пакет MC189|Items в файл (zlib, ровно как уходит клиенту) — для проверки загрузчика:
    // --items-bundle <файл>, затем MC189_ITEMS_BUNDLE=<файл> MC189-Launcher.jar --prepare-only --verify --no-optifine
    if let Some(i) = std::env::args().position(|a| a == "--items-bundle") {
        let file = std::env::args().nth(i + 1).unwrap_or_else(|| "items-bundle.bin".into());
        let reg = items::get();
        for e in &reg.errors {
            eprintln!("items: {e}");
        }
        std::fs::write(&file, &reg.bundle)?;
        println!("{file}: предметов {}, ошибок {}, {} байт zlib, хэш {}", reg.defs.len(), reg.errors.len(), reg.bundle.len(), reg.hash_hex());
        return Ok(());
    }
    // панель (Pterodactyl) даёт порт в SERVER_PORT
    // режим сервера (docs/SAO-MODE.md §1): опечатка в MC189_MODE — выход до открытия порта, а не космос молча
    match mode::init() {
        Ok(m) => println!("режим: {}", if m == mode::Mode::Sao { format!("sao ({})", mode::SAO_TITLE) } else { "space".into() }),
        Err(e) => {
            eprintln!("не запускаюсь: {e}");
            std::process::exit(1);
        }
    }
    let sao = mode::sao();
    let addr = std::env::var("MC189_ADDR").unwrap_or_else(|_| format!("0.0.0.0:{}", std::env::var("SERVER_PORT").unwrap_or_else(|_| "25565".into())));
    let started = std::time::Instant::now();
    // свои предметы (docs/ITEMS-V1.md): реестр, размер стопки для инвентаря
    let _ = inventory::CUSTOM_STACK.set(items::stack_of);
    let _ = proto::HEAD_X.set(|v| heads::hash_of_value(v).map_or(0, |h| heads::learn(&h, "Голова"))); // голова с картинкой от клиента (творческий) — запомнить
    {
        let reg = items::get();
        println!("свои предметы: {} (пакет {} байт, хэш {})", reg.defs.len(), reg.bundle.len(), &reg.hash_hex()[..12]);
        for e in &reg.errors {
            println!("  предметы: {e}");
        }
    }
    let dir = std::env::var("MC189_WORLD").unwrap_or_else(|_| "world".into());
    // замок папки космоса на всё время работы: перенос --planets-v3-migrate --apply при работающем сервере откажется,
    // а второй сервер на тот же мир (или сервер посреди переноса) не стартует
    // в sao космоса на диске нет — замок на папке плоского мира
    let _world_lock = match planets_migrate::lock_world(&world_dirs(&dir)[if sao { EARTH } else { SPACE }]) {
        Ok(l) => l,
        Err(e) => {
            eprintln!("не запускаюсь: {e}");
            std::process::exit(1);
        }
    };
    if !sao {
        planets_migrate::startup_warning(&world_dirs(&dir)[SPACE]);
        planet_transit::warm_maps(); // карты планет для клиентов v3 (MAP) — в фоне
    }
    let motd = std::env::var("MC189_MOTD").unwrap_or_else(|_| if sao { "§b§lSAO: §fBullet Ascension".into() } else { "§bСервер 1.8.9 на Rust".into() });
    let sh = Arc::new(Shared {
        // в sao вектор той же длины (индексы wid не ломаются): мир 0 плоский, остальные выключены (без папок)
        worlds: world_dirs(&dir).into_iter().enumerate().map(|(i, d)| Mutex::new(World::new(d, world_kind(i)))).collect(),
        players: Mutex::new(HashMap::new()),
        next_eid: AtomicI32::new(1),
        ticks: AtomicI64::new(6000),
        motd,
        perms: Mutex::new(perms::Perms::load()),
        ships: Mutex::new(ships::Ships::load(world_dirs(&dir))),
        accounts: Mutex::new(accounts::Accounts::load()),
        drops: Mutex::new(HashMap::new()),
        placed: Mutex::new(skills::Placed::load(world_dirs(&dir))),
        furn: Mutex::new(furnace::Furnaces::load(world_dirs(&dir))),
        chests: Mutex::new(chest::Chests::load(world_dirs(&dir))),
        signs: Mutex::new(signs::Signs::load(world_dirs(&dir))),
        skulls: Mutex::new(heads::Skulls::load(world_dirs(&dir))),
        towers: Mutex::new(towers::Towers::default()),
    });
    // башни ИИ: места из towers.json (новые — сверкой с миром), генератор узнаёт их до первого куба мира планеты
    // в sao башен, руин и кораблей нет (docs/SAO-MODE.md §4)
    if !sao {
        if let Err(e) = towers::init(&sh, &world_dirs(&dir)) {
            eprintln!("не запускаюсь: {e}");
            std::process::exit(1);
        }
        towers::spawn_ticker(sh.clone());
    }
    furnace::spawn_ticker(sh.clone());
    if !sao {
        ruins::preload();
    }
    chest::spawn_ticker(sh.clone());
    if !sao {
        ships::spawn_ticker(sh.clone());
    }
    ui::spawn_ticker(sh.clone()); // окна интерфейса: обновление открытого ангара раз в секунду
    skills::spawn_ticker(sh.clone()); // навыки: строки опыта, посещение точек навигации
    let _ = navpoints::points(); // navpoints.json: прочитать или создать из меток v2
    let listener = TcpListener::bind(&addr).await.with_context(|| format!("не занять {addr}"))?;
    println!("mc189-server: слушаю {addr}, мир в {dir}");
    modules::init(sh.clone());
    lobby::start(sh.clone()); // сущности лобби и tick модулей (ABI 4)
    // эту строку ждёт панель, чтобы показать «запущен»
    println!("Done ({:.3}s)! For help, type \"help\"", started.elapsed().as_secs_f64());

    if bridge::is_lobby() {
        admin::set_frozen(6000); // лобби: всегда полдень
    }
    items::watch(sh.clone()); // новые модели предметов — без перезапуска
    // предметы на земле: полёт и падение
    {
        let sh = sh.clone();
        std::thread::spawn(move || {
            for n in 0u64.. {
                std::thread::sleep(Duration::from_millis(50));
                sh.move_drops(n);
            }
        });
    }
    // время суток + автосохранение
    {
        let sh = sh.clone();
        tokio::spawn(async move {
            let mut t = tokio::time::interval(Duration::from_secs(1));
            let mut n = 0u64;
            loop {
                t.tick().await;
                let ticks = sh.ticks.fetch_add(20, Ordering::Relaxed) + 20;
                // в космосе время стоит (отрицательное — без смены суток), на земле идёт
                let space = Buf::packet(0x03).i64(ticks).i64(-6000).take();
                sh.broadcast_with(None, |p| Some(if space_sky(p.wid) { space.clone() } else { p.zone_fx.time_packet(ticks) }));
                n += 1;
                sh.expire_drops();
                signs::tick(&sh, n);
                heads::tick(&sh, n);
                if n % 30 == 0 {
                    // башни раньше миров (docs/TOWERS-DRILL-5G.md §4)
                    if !mode::sao() {
                        towers::save(&sh, false);
                    }
                    // сундуки раньше профилей: при сбое между ними предмет скорее пропадёт, чем размножится
                    chest::save_shared(&sh.chests, false);
                    sh.save_profiles();
                    let c: usize = sh.worlds.iter().map(|w| w.lock().unwrap().save()).sum();
                    skills::Placed::save_shared(&sh.placed);
                    furnace::save_shared(&sh.furn, false);
                    if c > 0 {
                        println!("сохранено чанков: {c}");
                    }
                }
            }
        });
    }
    {
        let sh = sh.clone();
        tokio::spawn(async move {
            let _ = tokio::signal::ctrl_c().await;
            stop(&sh);
        });
    }
    #[cfg(unix)]
    {
        // SIGTERM (systemd/деплой) — тоже штатная остановка с сохранением
        let sh = sh.clone();
        tokio::spawn(async move {
            if let Ok(mut s) = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate()) {
                s.recv().await;
                stop(&sh);
            }
        });
    }
    // консоль (панель шлёт сюда команды, кнопка «Стоп» — stop)
    {
        let sh = sh.clone();
        tokio::spawn(async move {
            use tokio::io::AsyncBufReadExt;
            let mut lines = tokio::io::BufReader::new(tokio::io::stdin()).lines();
            while let Ok(Some(line)) = lines.next_line().await {
                let sh = sh.clone();
                // модули могут думать долго — не в потоке приёма
                tokio::task::spawn_blocking(move || console(&sh, line.trim()));
            }
        });
    }

    loop {
        let (mut stream, peer) = listener.accept().await?;
        let sh = sh.clone();
        tokio::spawn(async move {
            // за прокси (docs/BRIDGE.md) — настоящий адрес игрока из строки PROXY
            let peer = bridge::real_peer(&mut stream, peer).await;
            // запросы студии для Dot (http.rs, docs/DOT-STUDIO.md) — на том же порту
            if http::is_http(&stream).await {
                if let Err(e) = http::serve(stream).await {
                    println!("{peer}: http: {e}");
                }
                return;
            }
            if let Err(e) = handle(stream, sh).await {
                let msg = e.to_string();
                if !msg.contains("early eof") {
                    println!("{peer}: {msg}");
                }
            }
        });
    }
}

/// Сохранить миры, выключить модули, выйти.
fn stop(sh: &Shared) -> ! {
    let sao = mode::sao();
    if !sao {
        towers::save(sh, true);
    }
    chest::save_shared(&sh.chests, true);
    signs::save_now(sh);
    heads::save_now(sh);
    sh.save_profiles();
    let c: usize = sh.worlds.iter().map(|w| w.lock().unwrap().save()).sum();
    // sao: кораблей нет, а save_all создал бы папки всех миров
    if !sao {
        sh.ships.lock().unwrap().save_all();
    }
    skills::Placed::save_shared(&sh.placed);
    furnace::save_shared(&sh.furn, true);
    println!("остановка: сохранено чанков {c}");
    modules::shutdown();
    std::process::exit(0);
}

fn strip_colors(s: &str) -> String {
    let mut out = String::new();
    let mut skip = false;
    for c in s.chars() {
        if skip {
            skip = false;
        } else if c == '§' {
            skip = true;
        } else {
            out.push(c);
        }
    }
    out
}

/// Что перечитывает с диска консольная `reload` (docs/CONFIG.md): имя, файлы, команда модуля (None — само ядро).
const RELOADS: &[(&str, &str, Option<&str>)] = &[
    ("modes", "modes.json", None),
    ("items", "items/", None),
    ("heads", "heads/", None),
    ("npc", "module/npc/npcs.json", Some("npc")),
    ("holograms", "module/holograms/holograms.json", Some("holo")),
    ("lobbyitems", "module/lobbyitems/config.json", Some("hotbar")),
    ("cases", "module/cases/cases.json", Some("case")),
];

/// `reload [что]` — применить правки файлов без перезапуска. Ошибка в файле — остаётся прежняя настройка.
fn console_reload(sh: &Arc<Shared>, what: Option<&str>) {
    let what = what.filter(|w| *w != "all");
    if let Some(w) = what.filter(|w| !RELOADS.iter().any(|r| r.0 == *w)) {
        println!("reload: не знаю «{w}». Можно:");
        for (n, f, _) in RELOADS {
            println!("  reload {n} — {f}");
        }
        return;
    }
    for (n, f, m) in RELOADS.iter().filter(|r| what.map_or(true, |w| w == r.0)) {
        println!("[reload] {n} ({f}):");
        match (*n, m) {
            (_, Some(cmd)) => {
                if !modules::command(modules::CONSOLE, cmd, "reload") {
                    println!("  модуля нет на этом сервере");
                }
            }
            ("modes", _) => match modes::reload() {
                Ok(n) => println!("  режимов {n}"),
                Err(e) => println!("  ОШИБКА: {e} — осталось прежнее меню"),
            },
            ("items", _) => items::reload_all(sh).iter().for_each(|l| println!("  {}", strip_colors(l))),
            _ => println!("  в таблице {}", heads::reload()),
        }
    }
}

fn console(sh: &Arc<Shared>, line: &str) {
    let args: Vec<&str> = line.split_whitespace().collect();
    match args.first().copied().unwrap_or("") {
        "" => {}
        "stop" | "end" | "exit" => stop(sh),
        "reload" => console_reload(sh, args.get(1).copied()),
        "modes" | "menu" | "item" | "items" if args.get(1) == Some(&"reload") => console_reload(sh, Some(if args[0].starts_with('m') { "modes" } else { "items" })),
        "help" | "?" => println!("reload [modes|items|heads|npc|holograms|lobbyitems|cases] — применить правки файлов, stop, list, say <текст>, save, day|night|time set|add …, weather clear|rain, tp <кого> <к кому>|<x y z>, heal|kill|clear <ник>, gm <0-3> <ник>, kick|ban <ник> [причина], unban <ник>, banlist, op|deop <ник>, ops, group …, account pass <ник> <пароль>|reset <ник>|delete <ник>, accounts, module list|reload [id]|load <файл>|unload <id>"),
        "accounts" => println!("аккаунтов: {}", sh.accounts.lock().unwrap().count()),
        "heads" if args.get(1) == Some(&"reload") => println!("головы: в таблице {}", heads::reload()),
        "account" => match (args.get(1).copied(), args.get(2)) {
            (Some("pass"), Some(n)) => match args.get(3) {
                Some(p) if p.chars().count() >= 4 && args.len() == 4 => match sh.accounts.lock().unwrap().set_password(n, p) {
                    Ok(()) => println!("{n}: пароль изменён"),
                    Err(e) => println!("{n}: не вышло — {e}"),
                },
                _ => println!("account pass <ник> <новый пароль> — не короче 4 знаков, без пробелов"),
            },
            (Some("reset"), Some(n)) => {
                let p = accounts::temp_password();
                match sh.accounts.lock().unwrap().set_password(n, &p) {
                    Ok(()) => println!("{n}: временный пароль — {p}  (передай игроку; сменит он его в профиле лаунчера)"),
                    Err(e) => println!("{n}: не вышло — {e}"),
                }
            }
            (Some("delete"), Some(n)) => match sh.accounts.lock().unwrap().delete(n) {
                Ok(()) => println!("{n}: аккаунт удалён, ник свободен — занять его может любой"),
                Err(e) => println!("{n}: не вышло — {e}"),
            },
            _ => println!("account pass <ник> <пароль> — сменить пароль; account reset <ник> — выдать временный; account delete <ник> — удалить аккаунт"),
        },
        "op" | "deop" => match args.get(1) {
            Some(n) => {
                let on = args[0] == "op";
                let changed = sh.perms.lock().unwrap().op(n, on);
                println!("{n}: {}{}", if on { "оператор" } else { "не оператор" }, if changed { "" } else { " (уже)" });
                sh.tell(n, if on { "§aТы теперь оператор" } else { "§eТы больше не оператор" });
            }
            None => println!("op <ник>"),
        },
        "ops" => println!("операторы: {}", sh.perms.lock().unwrap().ops().join(", ")),
        "group" | "perm" if sh.perms.lock().unwrap().roles().is_some() => println!("группы и права — в модуле ролей: lp help"),
        "group" | "perm" => {
            for l in sh.perms.lock().unwrap().command(&args[1..]) {
                println!("{}", strip_colors(&l));
            }
        }
        "list" => {
            let names: Vec<String> = sh.players.lock().unwrap().values().map(|p| p.name.clone()).collect();
            println!("онлайн ({}): {}", names.len(), names.join(", "));
        }
        "say" => sh.broadcast_chat(&format!("§d[Сервер] {}", args[1..].join(" "))),
        "save" => {
            let c: usize = sh.worlds.iter().map(|w| w.lock().unwrap().save()).sum();
            println!("сохранено кубов: {c}");
        }
        // точка появления от модуля режима (лобби «Хамелеона»): x y z
        // mapworld <номер мира> — перечитать карту world_mapN с диска (новую положили, старую заменили) без перезапуска
        "mapworld" => match args.get(1).and_then(|v| v.parse::<usize>().ok()).filter(|w| world_kind(*w) == WorldKind::Map) {
            Some(w) if sh.players.lock().unwrap().values().any(|p| p.wid == w) => println!("mapworld: на карте {w} есть игроки"),
            Some(w) => {
                let dir = std::env::var("MC189_WORLD").unwrap_or_else(|_| "world".into());
                let n = World::new(world_dirs(&dir).swap_remove(w), WorldKind::Map);
                *sh.worlds[w].lock().unwrap() = n;
                println!("mapworld: карта {w} перечитана");
            }
            None => println!("mapworld <номер мира {}…{}>", world::MAP0, world::MAP0 + world::MAPS - 1),
        },
        "sethub" => match args[1..].iter().map(|s| s.parse::<f64>().ok().filter(|v| v.is_finite())).collect::<Option<Vec<_>>>().as_deref() {
            Some(&[x, y, z]) => {
                let h = hub();
                if (h.1 - x).abs() + (h.2 - y).abs() + (h.3 - z).abs() > 0.01 {
                    accounts::set_hub(h.0, x, y, z, 0.0);
                    println!("точка появления: {x} {y} {z}");
                }
            }
            _ => println!("sethub <x> <y> <z>"),
        },
        "module" | "modules" => modules::console(&args[1..]),
        c => match admin::on_player(sh, c, &args[1..], "Сервер") {
            Some(t) => println!("{}", strip_colors(&t)),
            // команды модулей от консоли (отправитель modules::CONSOLE: ник CONSOLE, все права)
            None if modules::command(modules::CONSOLE, c, &args[1..].join(" ")) => {}
            None => println!("неизвестная команда {c}. help — список"),
        },
    }
}

/// Поставить блок в мире и показать всем (кроме except — он уже видит). None — не изменился. Возвращает старый.
fn apply_block(sh: &Shared, wid: usize, x: i32, y: i32, z: i32, b: BlockState, except: Option<i32>) -> Option<BlockState> {
    apply_block_ex(sh, wid, x, y, z, b, except, None, false)
}

/// То же; drill = Some(ждали) — правка буром корабля (drill.rs): только если на месте ровно «ждали» и куб годен буру
/// (не изменён или изменён только буром), куб остаётся «только буром». Иначе None (и при другом блоке на месте).
/// quiet — без частиц и звука разрушения (редактор построек).
fn apply_block_ex(sh: &Shared, wid: usize, x: i32, y: i32, z: i32, b: BlockState, except: Option<i32>, drill: Option<BlockState>, quiet: bool) -> Option<BlockState> {
    // ядро живой башни ИИ — только путём башен (кирка-молот, модули, редактор — мимо)
    if towers::guarded(sh, wid, x, y, z) {
        return None;
    }
    let (old, full, hidden) = {
        let mut w = sh.worlds[wid].lock().unwrap();
        // стена космоса и дно мира планеты — никому, в том числе модулям (h_set_block) и печам/кнопкам
        if w.protected(x, y, z) {
            return None;
        }
        let old = w.get(x, y, z);
        // каким куб был до правки: закрытый со всех сторон клиенту не слали, а сплошной мог закрывать соседей
        let full = w.is_full(x >> 4, y >> 4, z >> 4);
        let hidden = full && w.enclosed(x >> 4, y >> 4, z >> 4);
        match drill {
            Some(want) => {
                if old != want || !w.set_drill(x, y, z, b) {
                    return None;
                }
            }
            None => {
                if !w.set(x, y, z, b) {
                    return None;
                }
            }
        }
        (old, full, hidden)
    };
    let alone = placing::client_knows(b) && !hidden;
    // кому ушёл одиночный (решаем один раз: «свежесть» столбца меняется, пока рассылаем)
    let told = std::cell::RefCell::new(HashSet::new());
    let single = |v: &Player| {
        let yes = alone && !v.recent.fresh(v.view_block(x, z).chunk(x >> 4, z >> 4));
        if yes {
            told.borrow_mut().insert(v.uuid);
        }
        yes
    };
    // у каждого зрителя — свой образ блока (замкнутый мир планеты; в остальных мирах сдвига нет)
    sh.broadcast_with(None, |v| {
        let (bx, cy, bz) = v.view_block(x, z).block(x, y, z);
        (v.wid == wid && (!v.tall || single(v)) && (0..v.ch).contains(&cy)).then(|| block_change(bx, cy, bz, b))
    });
    // куб целиком — высокому клиенту, которому нельзя одиночный; открылся сплошной куб — ещё и его сплошные соседи (их могли не слать
    // как закрытые). Одинаковый куб всем подряд слать нельзя: в нём ещё нет блоков, которые клиент поставил следом, и они мигали бы
    let (own, near) = {
        let w = sh.worlds[wid].lock().unwrap();
        changed_cubes(&w, x >> 4, y >> 4, z >> 4, full)
    };
    for (((cx, cz), cubes), main) in own.into_iter().map(|g| (g, true)).chain(near.into_iter().map(|g| (g, false))) {
        sh.broadcast_with(None, |v| {
            if v.tall && v.wid == wid && !(main && told.borrow().contains(&v.uuid)) {
                let c = v.view_block(x, z).chunk(cx, cz);
                let m = cubes_msg(c.0, c.1, v.wy >> 4, v.ch >> 4, &cubes);
                if m.is_some() {
                    v.recent.mark(c);
                }
                m
            } else {
                None
            }
        });
    }
    if old >> 4 != b >> 4 && signs::kind(old >> 4).is_some() {
        signs::removed(sh, (wid, x, y, z));
    }
    if old >> 4 == heads::BLOCK && b >> 4 != heads::BLOCK {
        heads::removed(sh, (wid, x, y, z));
    }
    if chest::is_container(old >> 4) && !chest::is_container(b >> 4) {
        chest::removed(sh, (wid, x, y, z));
    }
    if old >> 4 == 1036 {
        towers::on_block_changed(sh, wid, x, y, z, old, b, except); // узел башни ИИ
    }
    // звук установки (в 1.8.9 его проигрывает сервер — и самому строителю): только когда блок поставил игрок
    if b != AIR && except.is_some() && old >> 4 != b >> 4 {
        let (name, vol, pitch) = blocks::place_sound(b);
        let (px, py, pz) = (x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5);
        sh.broadcast_with(None, |v| {
            let f = v.view_block(x, z);
            let (dx, dz) = (v.x - px, v.z - pz);
            (v.wid == wid && dx * dx + dz * dz < 48.0 * 48.0).then(|| {
                Buf::packet(0x29)
                    .string(&name)
                    .i32((f.x(px) * 8.0) as i32)
                    .i32((f.y(py) * 8.0) as i32)
                    .i32((f.z(pz) * 8.0) as i32)
                    .f32(vol)
                    .u8((pitch * 63.0).round().clamp(0.0, 255.0) as u8)
                    .take()
            })
        });
    }
    if b == AIR && old != AIR && !quiet {
        // частицы и звук разрушения для остальных
        let data = ((old >> 4) as i32) | (((old & 15) as i32) << 12);
        sh.broadcast_with(except, |v| {
            let (bx, cy, bz) = v.view_block(x, z).block(x, y, z);
            (v.wid == wid && (0..v.ch).contains(&cy)).then(|| Buf::packet(0x28).i32(2001).position(bx, cy, bz).i32(data).bool(false).take())
        });
    }
    Some(old)
}

/// Много блоков сразу (редактор мира): записать, разослать затронутые кубы/столбцы тем, кто их видит.
/// Возвращает прежние значения по порядку (только изменённые) — для отмены.
fn apply_bulk(sh: &Shared, wid: usize, changes: Vec<(i32, i32, i32, BlockState)>) -> Vec<(i32, i32, i32, BlockState)> {
    let mut old = Vec::new();
    let mut now: HashMap<(i32, i32, i32), BlockState> = HashMap::new();
    // ядра живых башен ИИ редактор пропускает (проверка — до замка мира; сообщение в консоль)
    let changes: Vec<(i32, i32, i32, BlockState)> = if planet_world::planet_of(wid).is_some() {
        changes
            .into_iter()
            .filter(|&(x, y, z, _)| {
                let g = space_towers::core_at(wid, x, y, z).is_some() && towers::guarded(sh, wid, x, y, z);
                if g {
                    println!("редактор: ядро башни ИИ в {x} {y} {z} пропущено");
                }
                !g
            })
            .collect()
    } else {
        changes
    };
    {
        let w = sh.worlds[wid].lock().unwrap();
        let mut rd = edit::Reader::new(&w);
        for (x, y, z, b) in changes {
            if !(MIN_Y..=MAX_Y).contains(&y) || w.protected(x, y, z) {
                continue;
            }

            let o = match now.get(&(x, y, z)) {
                Some(&v) => v,
                None => rd.get(x, y, z),
            };
            if o == b {
                continue;
            }
            old.push((x, y, z, o));
            now.insert((x, y, z), b);
        }
    }
    let nodes_hit: Vec<(i32, i32, i32, BlockState, BlockState)> = old.iter().filter(|o| o.3 >> 4 == 1036).map(|o| (o.0, o.1, o.2, o.3, now.get(&(o.0, o.1, o.2)).copied().unwrap_or(AIR))).collect();
    if now.is_empty() {
        return old;
    }
    let mut touched: HashSet<(i32, i32, i32)> = HashSet::new();
    {
        let mut w = sh.worlds[wid].lock().unwrap();
        let mut pl = sh.placed.lock().unwrap();
        for (&(x, y, z), &b) in &now {
            w.set(x, y, z, b);
            touched.insert((x >> 4, y >> 4, z >> 4));
            // правки редактора (только операторы) не запоминаются — иначе //set на миллионы блоков раздул бы
            // placed.bin; очищенные клетки — забыть
            if b == AIR {
                pl.forget(wid, x, y, z);
            }
        }
    }
    // кубы для высоких клиентов: изменённые + сплошные соседи (их могли не слать как закрытые)
    let mut cols: HashMap<(i32, i32), Vec<(i32, Vec<u16>)>> = HashMap::new();
    {
        let w = sh.worlds[wid].lock().unwrap();
        let mut all: HashSet<(i32, i32, i32)> = touched.clone();
        for &(cx, cy, cz) in &touched {
            for (dx, dy, dz) in [(0, 1, 0), (0, -1, 0), (1, 0, 0), (-1, 0, 0), (0, 0, 1), (0, 0, -1)] {
                let k = (cx + dx, cy + dy, cz + dz);
                if !touched.contains(&k) && w.is_full(k.0, k.1, k.2) {
                    all.insert(k);
                }
            }
        }
        // замкнутый мир: один куб в двух образах (выделение у шва) — один раз, по каноническому номеру
        let all: HashSet<(i32, i32, i32)> = all.into_iter().map(|(cx, cy, cz)| (wrap::canon_i(wid, cx * 16) >> 4, cy, wrap::canon_i(wid, cz * 16) >> 4)).collect();
        for (cx, cy, cz) in all {
            let c = w.cube(cx, cy, cz, &mut None).unwrap_or_else(|| vec![AIR; 4096]);
            cols.entry((cx, cz)).or_default().push((cy, c));
        }
    }
    let viewers: Vec<(UnboundedSender<Out>, bool, i32, i32, i32, i32, i32, Arc<stream::Recent>)> = sh
        .players
        .lock()
        .unwrap()
        .values()
        .filter(|p| p.wid == wid)
        .map(|p| (p.tx.clone(), p.tall, p.wy, p.ch, (p.x.floor() as i32) >> 4, (p.z.floor() as i32) >> 4, p.vd, p.recent.clone()))
        .collect();
    for (tx, tall, wy, ch, pcx, pcz, vd, recent) in viewers {
        for (&(cx, cz), cubes) in &cols {
            // столбец — в образе зрителя (в незамкнутом мире тот же номер)
            let (cx, cz) = (wrap::near_chunk(wid, pcx, cx), wrap::near_chunk(wid, pcz, cz));
            if (cx - pcx).abs() > vd || (cz - pcz).abs() > vd {
                continue;
            }
            if tall {
                if let Some(m) = cubes_msg(cx, cz, wy >> 4, ch >> 4, cubes) {
                    recent.mark((cx, cz));
                    send(&tx, m);
                }
            } else {
                let body = sh.worlds[wid].lock().unwrap().column_packet(cx, cz, wy >> 4);
                send(&tx, body);
            }
        }
    }
    for (x, y, z, o, b) in nodes_hit {
        towers::on_block_changed(sh, wid, x, y, z, o, b, None);
    }
    old
}

async fn handle(stream: TcpStream, sh: Arc<Shared>) -> Result<()> {
    stream.set_nodelay(true)?;
    let (rd, mut wr) = stream.into_split();
    let mut rd = BufReader::new(rd);

    let hs = read_packet(&mut rd, false).await?;
    let mut r = Reader::new(&hs);
    if r.varint()? != 0 {
        bail!("ожидалось рукопожатие");
    }
    let proto = r.varint()?;
    let _host = r.string(255)?;
    let _port = r.u16()?;
    let next = r.varint()?;

    if next == 1 {
        // список серверов
        let _req = read_packet(&mut rd, false).await?;
        let online = sh.players.lock().unwrap().len();
        let json = serde_json::json!({
            "version": { "name": VERSION_NAME, "protocol": PROTOCOL },
            "players": { "max": MAX_PLAYERS, "online": online, "sample": [] },
            "description": { "text": sh.motd },
        });
        wr.write_all(&frame(&Buf::packet(0x00).string(&json.to_string()).take(), None)).await?;
        let ping = read_packet(&mut rd, false).await?;
        let mut r = Reader::new(&ping);
        if r.varint()? == 1 {
            let v = r.i64()?;
            wr.write_all(&frame(&Buf::packet(0x01).i64(v).take(), None)).await?;
        }
        return Ok(());
    }
    if next != 2 {
        bail!("неизвестное состояние {next}");
    }

    // вход
    let ls = read_packet(&mut rd, false).await?;
    let mut r = Reader::new(&ls);
    if r.varint()? != 0 {
        bail!("ожидался Login Start");
    }
    let name = r.string(16)?;
    let kick = |text: &str| frame(&Buf::packet(0x00).string(&chat_json(text)).take(), None);
    if proto != PROTOCOL {
        wr.write_all(&kick("Нужна версия Minecraft 1.8.9")).await?;
        return Ok(());
    }
    if name.is_empty() || name.len() > 16 || !name.chars().all(|c| c.is_ascii_alphanumeric() || c == '_') {
        wr.write_all(&kick("Ник: 1–16 символов, латиница, цифры и _")).await?;
        return Ok(());
    }
    let refuse = {
        let ps = sh.players.lock().unwrap();
        if ps.values().any(|p| p.name.eq_ignore_ascii_case(&name)) {
            Some("Игрок с таким ником уже на сервере")
        } else if ps.len() >= MAX_PLAYERS {
            Some("Сервер заполнен")
        } else {
            None
        }
    };
    if let Some(why) = refuse {
        wr.write_all(&kick(why)).await?;
        return Ok(());
    }
    let uuid = offline_uuid(&name);
    wr.write_all(&frame(&Buf::packet(0x03).varint(THRESHOLD as i32).take(), None)).await?;
    wr.write_all(&frame(&Buf::packet(0x02).string(&uuid_str(&uuid)).string(&name).take(), Some(THRESHOLD)))
        .await?;

    // писатель: всё, что уходит игроку, идёт через канал
    let (tx, mut rx) = unbounded_channel::<Out>();
    let writer = tokio::spawn(async move {
        // замер сжатия рельефа за соединение: тел, байт до/после, мс CPU
        let (mut zn, mut zin, mut zout, mut zus, mut zlow) = (0u64, 0u64, 0u64, 0u64, 0u64);
        let lvl = body_zlib_level();
        while let Some(o) = rx.recv().await {
            match o {
                Out::Pkt(b) => {
                    if wr.write_all(&b).await.is_err() {
                        break;
                    }
                }
                Out::Body(b, pending) => {
                    let n = b.len();
                    // большое тело сжимается на потоке для блокирующей работы: не держит поток tokio
                    // дорогой уровень — только в свободном слоте на весь сервер (иначе 1): см. body_zlib_slots
                    let (l, slot) = if n > THRESHOLD { body_level(lvl, &ZLIB_BUSY, body_zlib_slots()) } else { (lvl, None) };
                    if l != lvl {
                        zlow += 1;
                    }
                    let job = move || {
                        let t = std::time::Instant::now();
                        let f = frame_level(&b, Some(THRESHOLD), l);
                        drop(slot);
                        (f, t.elapsed().as_micros() as u64)
                    };
                    let (f, us) = if n > 16 * 1024 { tokio::task::spawn_blocking(job).await.unwrap_or_default() } else { job() };
                    (zn, zin, zout, zus) = (zn + 1, zin + n as u64, zout + f.len() as u64, zus + us);
                    let ok = wr.write_all(&f).await.is_ok();
                    pending.fetch_sub(n, Ordering::Relaxed);
                    if !ok {
                        break;
                    }
                }
                Out::Close => break,
            }
        }
        if zn > 0 {
            println!("сжатие рельефа за соединение: тел {zn}, {} КБ → {} КБ, {} мс CPU (zlib {lvl}, из них уровнем 1 — нет слота: {zlow})", zin / 1024, zout / 1024, zus / 1000);
        }
        let _ = wr.shutdown().await;
    });

    let eid = sh.next_eid.fetch_add(1, Ordering::Relaxed);
    let mut conn = Conn {
        sh: sh.clone(),
        eid,
        tx: tx.clone(),
        view: HashSet::new(),
        center: (i32::MAX, 0),
        inv: inventory::Inv::default(),
        locks: Default::default(),
        table: None,
        furnace: None,
        chest: None,
        sign_edit: None,
        modes_open: None,
        repair: None,
        craft_x: 0,
        health: survival::MAX_HEALTH,
        dead: false,
        air_top: None,
        regen_at: std::time::Instant::now(),
        placed: std::cell::Cell::new(0),
        dig: None,
        held: 0,
        gamemode: 1,
        wy: 0,
        pending_y: None,
        pending_xz: None,
        pending_at: std::time::Instant::now(),
        caps_dual: false,
        rocks_at: None,
        wrap_at: None,
        rocks_stale: std::cell::Cell::new(false),
        client_wy: 0,
        seamless: false,
        offhand_client: false,
        tall: false,
        wid: EARTH,
        ch: 256,
        vd: VIEW,
        vrd: 0,
        sent_lo: 0,
        sent_hi: -1,
        zone_fx: Default::default(),
        respawn_at: None,
        soft_land: false,
        edit: edit::Session::default(),
        name: name.clone(),
        ship: None,
        transit: None,
        planet_cd: None,
        planet_client: false,
        planet_wall_at: None,
        maps_sent: [0; planet_world::PLANET_COUNT],
        zone: Arc::new(towers::ZoneCell::default()),
        rad_seen: 0,
        core_hit_at: None,
        drill: drill::Drill::default(),
        stream: stream::Stream::new(tx.clone()),
    };
    conn.stream.spawn(sh.clone());
    let res = conn.play(&mut rd, name.clone(), uuid).await;
    conn.drill_stop(0, ""); // трещины бура у остальных — сбросить
    conn.close_table(false);
    conn.leave(&name, &uuid);
    let _ = tx.send(Out::Close);
    let _ = writer.await;
    res
}

struct Conn {
    sh: Arc<Shared>,
    eid: i32,
    tx: UnboundedSender<Out>,
    view: HashSet<(i32, i32)>,
    center: (i32, i32),
    /// инвентарь (survival.rs): в выживании его ведёт сервер, в творческом — пишет клиент
    inv: inventory::Inv,
    /// закреплённые предметы хотбара (locks.rs)
    locks: Arc<Vec<locks::Lock>>,
    /// открытый верстак 3×3 (craft.rs) и бросок редкости результата 2×2
    table: Option<craft::Table>,
    /// открытая печь (furnace.rs)
    furnace: Option<furnace::Key>,
    /// открытый сундук (chest.rs)
    chest: Option<chest::View>,
    /// табличка, которую игрок сейчас пишет (мировые координаты; signs.rs)
    sign_edit: Option<(i32, i32, i32)>,
    /// меню режимов открыл сервер (когда) — следующий клик MC189|ModesC в течение 2 минут принимается (modes.rs)
    modes_open: Option<std::time::Instant>,
    /// открытая станция ремонта (repair.rs)
    repair: Option<repair::Repair>,
    craft_x: u64,
    health: f32,
    dead: bool,
    /// высшая точка в воздухе с последнего касания земли (урон от падения)
    air_top: Option<f64>,
    regen_at: std::time::Instant,
    /// сколько блоков поставлено из руки (place_counted)
    placed: std::cell::Cell<u32>,
    /// выживание: какой блок начали копать (статус 0) и когда — ломать можно только его
    dig: Option<((i32, i32, i32), std::time::Instant)>,
    held: usize,
    gamemode: u8,
    /// низ окна высоты у клиента
    wy: i32,
    /// после сдвига окна: ждём подтверждения позиции (клиентский Y), до него Y из пакетов не верим
    pending_y: Option<f64>,
    /// после телепорта: куда (x, z) — до подтверждения клиентом его пакеты движения ещё со старого места, не верим им
    pending_xz: Option<(f64, f64)>,
    pending_at: std::time::Instant,
    /// клиент умеет переключаться на 1.21.11 (MC189|Caps, docs/DUAL.md)
    caps_dual: bool,
    /// где последний раз слали клиенту двойники глыб (космос)
    rocks_at: Option<(f64, f64, f64)>,
    /// замкнутый мир планеты: (x, z), от которых последний раз считались образы предметов, кораблей и меток
    wrap_at: Option<(f64, f64)>,
    /// в космосе впервые изменён куб — двойники пересчитать (раскопанная глыба больше не двойник)
    rocks_stale: std::cell::Cell<bool>,
    /// окно, в котором клиент СЕЙЧАС шлёт координаты (до подтверждения сдвига — старое)
    client_wy: i32,
    /// клиент со встроенным бесшовным сдвигом (ответил на MC189|Hello)
    seamless: bool,
    offhand_client: bool,
    /// клиент высокого мира (Hi версии 2): окно TALL_H, кольцо отрисовки
    tall: bool,
    /// мир: 0 — земля, 1 — космос
    wid: usize,
    /// высота окна клиента в блоках
    ch: i32,
    /// дальность прорисовки клиента (из настроек, 2..32) — по горизонтали
    vd: i32,
    /// дальность по вертикали из лаунчера клиента (0 — как по горизонтали)
    vrd: i32,
    /// какие слои окна (номера секций клиента) уже отправлены во все столбцы
    sent_lo: i32,
    sent_hi: i32,
    /// что действует в зоне, где я стою (ABI 13, zone.rs)
    zone_fx: Arc<zone::Zone>,
    /// где возродиться: место возрождения региона, где погиб
    respawn_at: Option<[f64; 4]>,
    /// зона отняла полёт: первое приземление — без урона
    soft_land: bool,
    /// редактор мира: выделение, буфер, отмена
    edit: edit::Session,
    name: String,
    /// id корабля, которым я управляю (ships.rs)
    ship: Option<i32>,
    /// идёт вход на планету или выход на орбиту (клиент v3 ждёт READY; planet_transit.rs)
    transit: Option<planet_transit::Transit>,
    /// вход и выход снова возможны с этого момента
    planet_cd: Option<std::time::Instant>,
    /// клиент знает MC189|Planet (MC189|Hi версии 3)
    planet_client: bool,
    /// когда последний раз писали «вход закрыт» (мягкая стена)
    planet_wall_at: Option<std::time::Instant>,
    /// какие карты планет (MAP, сторона n) уже посланы клиенту v3: 0 — никакой
    maps_sent: [usize; planet_world::PLANET_COUNT],
    /// заражённая зона башни ИИ (общая с Player): тикер пишет зону и счётчик доз
    zone: Arc<towers::ZoneCell>,
    /// сколько доз излучения уже применено
    rad_seen: u32,
    /// последний удар по ядру башни
    core_hit_at: Option<std::time::Instant>,
    /// бур корабля (drill.rs): ЛКМ пилота, цель, прогресс
    drill: drill::Drill,
    /// высокий клиент: очередь досылки столбцов и слоёв (stream.rs)
    stream: Arc<stream::Stream>,
}

impl Conn {
    /// Кадр этого соединения как зрителя точки (x, z) (см. Frame). Берёт мою позицию под замком игроков —
    /// не звать, держа этот замок (там — `Player::view`).
    fn view(&self, x: f64, z: f64) -> Frame {
        let (mx, _, mz) = self.cur_pos();
        Frame::view(self.wid, self.wy, mx, mz, x, z)
    }

    /// Ближайший ко мне образ точки (x, z) моего мира (команды телепорта, цели).
    fn near_me(&self, x: f64, z: f64) -> (f64, f64) {
        if wrap::period(self.wid).is_none() {
            return (x, z);
        }
        let (mx, _, mz) = self.cur_pos();
        (wrap::near(self.wid, mx, x), wrap::near(self.wid, mz, z))
    }

    fn hobuild_active(&self) -> bool {
        self.gamemode == 1 && self.can("hobuild")
            && self.sh.players.lock().unwrap().get(&self.eid).is_some_and(|p| p.hobuild)
    }

    fn block_in_reach(&self, x: i32, y: i32, z: i32) -> bool {
        build_reach(self.cur_pos(), (x, y, z))
    }
    fn send(&self, body: Vec<u8>) {
        send(&self.tx, body);
    }

    fn msg(&self, text: &str) {
        self.send(chat_packet(&chat_json(text), 0));
    }

    /// Досылает чанки вокруг игрока и выгружает дальние.
    /// force — переслать и уже загруженные столбцы (окно по высоте сдвинулось).
    fn update_view(&mut self, x: f64, z: f64, force: bool) {
        let c = ((x.floor() as i32) >> 4, (z.floor() as i32) >> 4);
        if c == self.center && !force {
            return;
        }
        self.center = c;
        let mut need: Vec<(i32, i32)> = Vec::new();
        let vd = self.vd;
        for dx in -vd..=vd {
            for dz in -vd..=vd {
                need.push((c.0 + dx, c.1 + dz));
            }
        }
        let needset: HashSet<_> = need.iter().copied().collect();
        let gone: Vec<_> = self.view.iter().filter(|k| !needset.contains(k)).copied().collect();
        if self.tall {
            // высокий клиент: только очередь (генерация и отправка — поток досылки, stream.rs)
            let mut st = self.stream.lock();
            st.center = c;
            for k in gone {
                self.view.remove(&k);
                st.unload_col(k);
            }
            need.retain(|k| force || !self.view.contains(k));
            let base = self.wy >> 4;
            let layers: Vec<i32> = (self.sent_lo..=self.sent_hi).map(|i| base + i).collect();
            for k in need {
                self.view.insert(k);
                st.add_col(k, layers.clone());
            }
            drop(st);
            self.stream.kick();
            return;
        }
        for k in gone {
            self.view.remove(&k);
            if self.tall {
                self.send(Buf::packet(0x3F).string("MC189|Unl").i32(k.0).i32(k.1).take());
            } else {
                self.send(unload_packet(k.0, k.1));
            }
        }
        need.retain(|k| force || !self.view.contains(k));
        need.sort_by_key(|k| (k.0 - c.0).pow(2) + (k.1 - c.1).pow(2));
        let bodies: Vec<Vec<Vec<u8>>> = {
            let w = self.sh.worlds[self.wid].lock().unwrap();
            let base = self.wy >> 4;
            need.iter().map(|&(cx, cz)| vec![w.column_packet(cx, cz, base)]).collect()
        };
        for (k, bs) in need.into_iter().zip(bodies) {
            self.view.insert(k);
            for b in bs {
                self.send(b);
            }
        }
    }

    async fn play(&mut self, rd: &mut BufReader<tokio::net::tcp::OwnedReadHalf>, name: String, uuid: [u8; 16]) -> Result<()> {
        // где появиться: сохранённое место или станция-хаб (новичок)
        let test = is_test_bot(&name);
        let mut prof = if test { None } else { accounts::load_profile(&name).filter(|p| p.wid < self.sh.worlds.len()) };
        // sao: единственный мир — 0; профиль из другого мира (скопированный accounts/players) — на точку появления
        if mode::sao() {
            // режимы: каждый вход — на точку появления (/setspawn), а не где вышел (мог выйти на карте или в пустоте)
            if let Some(p) = prof.as_mut() {
                let (w, x, y, z, yaw) = hub();
                (p.wid, p.x, p.y, p.z, p.yaw, p.pitch) = (w, x, y, z, yaw, 0.0);
                p.back = None;
            }
        }
        // «куда вернуться» вне мира построек — устаревшее (падение сервера посреди перехода): не держать
        if let Some(p) = prof.as_mut().filter(|p| p.wid != BUILD) {
            p.back = None;
        }
        // вышел из игры в мире построек, а права build уже нет — вернуть туда, откуда пришёл, с его вещами
        if let Some(p) = prof.as_mut().filter(|p| p.wid == BUILD && !self.sh.perms.lock().unwrap().has(&name, "build")) {
            let creative = std::mem::take(&mut p.inv);
            match p.back.take().filter(|b| b.wid != BUILD && b.wid < self.sh.worlds.len()) {
                Some(b) => {
                    (p.wid, p.x, p.y, p.z, p.yaw, p.pitch) = (b.wid, b.x, b.y, b.z, b.yaw, b.pitch);
                    (p.gamemode, p.health, p.inv) = (b.gamemode, b.health, b.inv);
                }
                None => {
                    let (w, x, y, z, yaw) = hub();
                    (p.wid, p.x, p.y, p.z, p.yaw, p.pitch, p.gamemode) = (w, x, y, z, yaw, 0.0, 0);
                }
            }
            p.build_inv = Some(creative);
        }
        let (mut wid, mut sx, mut sy, mut sz, mut yaw0, pitch0) = match &prof {
            Some(p) => (p.wid, p.x, p.y, p.z, p.yaw, p.pitch),
            None if test => (EARTH, SPAWN.0, SPAWN.1, SPAWN.2, 0.0, 0.0),
            None => {
                let (w, x, y, z, yaw) = hub();
                (w, x, y, z, yaw, 0.0)
            }
        };
        // страховка планет v3: блочных планет в космосе больше нет — игрок, чья сохранённая позиция там, где мог быть блок
        // старой планеты (s ≤ A + 13: внутри модели, на горе, дереве, руине; мир не перенесли --planets-v3-migrate или
        // перенесли с --zone body), появляется на станции-хабе, а не падает в пустоте
        let mut hubbed = false;
        if !mode::sao() && wid == SPACE && planet_transit::in_old_planet([sx, sy, sz]) {
            println!("{name}: сохранённая позиция ({sx:.0} {sy:.0} {sz:.0}) на месте блочной планеты — на станцию-хаб");
            (wid, sx, sy, sz, yaw0) = hub();
            hubbed = true;
        }
        // мир планеты: координаты в [0, W); нет опоры в 4 блоках под ногами (вышел из сети в воздухе) — на поверхность столбца
        if let Some(r) = planet_world::planet_of(wid) {
            let pw = planet_world::get(r);
            sx = sx.rem_euclid(pw.w as f64);
            sz = sz.rem_euclid(pw.w as f64);
            let w = self.sh.worlds[wid].lock().unwrap();
            let supported = (1..=4).any(|d| w.get(sx.floor() as i32, sy.floor() as i32 - d, sz.floor() as i32) != AIR);
            if !supported && sy > planet_world::FALL_Y as f64 {
                sy = planet_world::stand_in(&w, r, sx, sz);
            }
            drop(w);
        }
        match &prof {
            Some(p) => {
                self.gamemode = p.gamemode;
                self.inv = p.inv.clone();
                self.health = p.health;
            }
            None if !test => self.gamemode = 0, // новичок — выживание
            None => {}
        }
        self.wid = wid;
        let mut me = Player {
            name: name.clone(),
            uuid,
            x: sx,
            y: sy,
            z: sz,
            yaw: yaw0,
            pitch: pitch0,
            gamemode: self.gamemode,
            hobuild: false,
            sneaking: false,
            wy: window_for(sy),
            tall: false,
            wid,
            ch: 256,
            credits: prof.as_ref().map_or(0, |p| p.credits),
            inv: self.inv.clone(),
            held: 0,
            health: self.health,
            skin: None,
            skin_override: None,
            nametag_hidden: false,
            style: self.sh.perms.lock().unwrap().style(&name),
            hitbox: Vec::new(),
            zone_fx: Default::default(),
            sel: [None; 2],
            immortal: false,
            parts: 0x7F,
            vd: self.vd,
            recent: self.stream.recent.clone(),
            skills: prof.as_ref().map_or_else(skills::Data::default, |p| skills::Data::new(p.skills.clone(), p.visited.clone())),
            back: prof.as_ref().and_then(|p| p.back.clone()),
            build_inv: prof.as_ref().and_then(|p| p.build_inv.clone()),
            items: false,
            pending: Vec::new(),
            locks: Default::default(),
            zone: self.zone.clone(),
            tx: self.tx.clone(),
        };
        // здоровье — не больше максимума по выносливости
        self.health = self.health.min(me.skills.max_health());
        self.wy = me.wy;
        self.client_wy = me.wy;

        // Join Game
        self.send(
            Buf::packet(0x01)
                .i32(self.eid)
                .u8(self.gamemode)
                .i8(0)
                .u8(1)
                .u8(MAX_PLAYERS as u8)
                .string("flat")
                .bool(false)
                .take(),
        );
        let mut brand = Buf::default();
        brand.string("mc189-rust");
        self.send(Buf::packet(0x3F).string("MC|Brand").bytes(&brand.0).take());
        if let Some(why) = admin::banned(&name) {
            println!("{name}: в бане — вход отклонён");
            self.kick(&admin::ban_text(&why));
            return Ok(());
        }
        // вход по паролю (accounts.rs): вызов → ответ загрузчика; до него игрок не в мире
        let nonce = accounts::nonce();
        let registered = tokio::task::block_in_place(|| self.sh.accounts.lock().unwrap().key(&name).is_some());
        self.send(Buf::packet(0x3F).string("MC189|Hello").bytes(&nonce).u8(registered as u8).take());
        let mut early = match self.auth(rd, &name, &nonce).await? {
            Some(e) => e,
            None => return Ok(()), // выкинут
        };
        // Быстрый вход (docs/FAST-START.md Б1): настройки (дальность) и MC189|Hi, пришедшие вместе с паролем, — до первого
        // вида. Высокий клиент (Hi ≥ 2; новый загрузчик шлёт его до пароля) сразу получает наш вид от ближних столбцов —
        // без ванильных 0x21 (на планете 1,5 МБ до первого 0x08), которые он всё равно выбросил бы на MC189|Win, и без
        // 6–8 с под замком мира. Без Hi (ванильный и старый клиент) — прежний путь, но вид строится один раз, сразу с его
        // дальностью.
        let mut hi: Option<(i32, i32)> = None;
        let mut build: Option<String> = None;
        early.retain(|body| {
            let mut r = Reader::new(body);
            match r.varint() {
                Ok(0x15) => {
                    if let (Ok(_), Ok(vd)) = (r.string(16), r.i8()) {
                        self.vd = (vd as i32).clamp(2, 32);
                        me.vd = self.vd;
                    }
                    true // части скина и прочее — обычной обработкой ниже
                }
                Ok(0x17) if hi.is_none() && r.string(20).ok().as_deref() == Some("MC189|Hi") => {
                    let ver = if r.remaining() >= 4 { r.i32().unwrap_or(1) } else { 1 };
                    let vrd = if r.remaining() >= 4 { r.i32().unwrap_or(0) } else { 0 };
                    build = hi_build(&mut r);
                    if ver >= 2 {
                        hi = Some((ver, vrd));
                        false // обработан здесь
                    } else {
                        true
                    }
                }
                _ => true,
            }
        });
        self.send(Buf::packet(0x05).position(sx as i32, sy as i32 - self.wy, sz as i32).take());
        self.send(abilities(self.gamemode));
        let t = self.sh.ticks.load(Ordering::Relaxed);
        self.send(Buf::packet(0x03).i64(t).i64(if space_sky(wid) { -6000 } else { admin::tod(t) }).take());
        if let Some(w) = admin::weather_packet(wid) {
            self.send(w);
        }
        if hi.is_none() {
            self.update_view(sx, sz, false);
        }
        if hubbed {
            self.msg("§eНа месте, где ты был, больше нет блочной планеты. Ты на станции-хабе. Планеты — по кораблю: /nav");
        }

        // другие игроки ↔ я
        {
            let mut ps = self.sh.players.lock().unwrap();
            // скрытые ники (модуль, ABI 5): команда со всеми, у кого ник скрыт
            let hidden: Vec<String> = ps.values().filter(|p| p.nametag_hidden).map(|p| p.name.clone()).collect();
            self.send(nametag_team_create(&hidden));
            self.send(player_list_add(&me));
            let mine = role_show(&me.name, false, &me.style);
            mine.iter().for_each(|b| self.send(b.clone()));
            for (id, p) in ps.iter() {
                self.send(player_list_add(p));
                send(&p.tx, player_list_add(&me));
                role_show(&p.name, p.nametag_hidden, &p.style).into_iter().for_each(|b| self.send(b));
                mine.iter().for_each(|b| send(&p.tx, b.clone()));
                if let Some(s) = p.skin_override.as_ref().or(p.skin.as_ref()) {
                    self.send(s.clone());
                }
                if p.wid == me.wid {
                    self.send(spawn_player(*id, p, me.view(p.x, p.z)));
                    for b in survival::equipment(*id, p) {
                        self.send(b);
                    }
                    self.send(survival::offhand_equipment(*id, p.inv.offhand));
                    send(&p.tx, spawn_player(self.eid, &me, p.view(me.x, me.z)));
                    for b in survival::equipment(self.eid, &me) {
                        send(&p.tx, b);
                    }
                    send(&p.tx, survival::offhand_equipment(self.eid, me.inv.offhand));
                }
            }
            ps.insert(self.eid, me);
        }
        match hi {
            Some((ver, vrd)) => {
                // как MC189|Hi в on_packet, но до первого вида: World, Win, 0x08 и поток досылки от ближних столбцов
                self.vrd = vrd.clamp(0, 32);
                self.seamless = true;
                self.planet_client = ver >= 3;
                self.enter_tall();
            }
            None => {
                self.send(position_look(sx, sy - self.wy as f64, sz, yaw0, pitch0));
                self.pending_y = Some(sy - self.wy as f64);
            }
        }
        self.send(parts_meta(self.eid, 0x7F));
        self.send(survival::window_items(&self.inv));
        self.sh.skill_effects(self.eid); // максимум здоровья (до 0x06) и спешка
        self.send_health();
        self.send_drops();
        if modules::hits_claimed() {
            // мини-режим («Хамелеон») — здоровается сам, своим оповещением
            self.sh.greet(&name, true);
        } else if mode::sao() {
            // вход — в лобби: без надписи режима на весь экран и без его названия в приветствии (просьба юзера, 16 дек)
            self.sh.greet(&name, true);
            self.msg("§bДобро пожаловать! §7Команды: /help");
        } else {
            self.sh.greet(&name, true);
            self.msg("§7Команды: /help");
        }
        modules::join(self.eid);
        // выпуск загрузчика (docs/CLIENT-UPDATES.md): опубликован новее — пусть перезапустит лаунчер, он обновится сам
        if hi.is_some() && !is_test_bot(&name) {
            if let Some(want) = std::fs::read_to_string("client_build.txt").ok().map(|s| s.trim().to_string()).filter(|s| !s.is_empty()) {
                if build.as_deref() != Some(want.as_str()) {
                    println!("{name}: клиент {} (опубликован {want})", build.as_deref().unwrap_or("без метки"));
                    self.msg("§eВышло обновление клиента. §fПерезапусти лаунчер Cadance — он обновится сам, перекачивать не нужно.");
                }
            }
        }
        // свои предметы (5000+, docs/ITEMS-V1.md): старый лаунчер их не знает — игра у него упала бы на таком слоте.
        // Новый клиент присылает MC189|ItemsHave сразу после входа; кто не прислал за 20 с — просим обновить лаунчер.
        if !is_test_bot(&name) {
            let (sh, eid, tx) = (self.sh.clone(), self.eid, self.tx.clone());
            tokio::spawn(async move {
                tokio::time::sleep(Duration::from_secs(20)).await;
                let old = sh.players.lock().unwrap().get(&eid).is_some_and(|p| !p.items);
                if old {
                    kick(&tx, "§eОбнови лаунчер: на сервере появились свои предметы.
§7Скачай новую версию лаунчера и зайди снова.");
                }
            });
        }
        if !mode::sao() {
            self.ship_sync(None);
            // корабли v2: стартовый корабль (не тест-ботам) и метки навигации
            if !test && self.sh.ship_starter(&name, self.wid).is_some() {
                self.msg("§aТебе выдан стартовый корабль. /ship call — вызвать");
            }
            self.send_marks();
        }
        self.wrap_at = Some((sx, sz)); // образы выше посчитаны от места входа
        // что клиент успел прислать, пока шла проверка пароля (MC189|Hi, скин, настройки)
        for body in early {
            let mut r = Reader::new(&body);
            let id = r.varint()?;
            self.on_packet(id, &mut r)?;
        }

        // keep-alive
        {
            let tx = self.tx.clone();
            tokio::spawn(async move {
                let mut t = tokio::time::interval(Duration::from_secs(10));
                let mut id = 1;
                loop {
                    t.tick().await;
                    if tx.send(Out::Pkt(framed(&Buf::packet(0x00).varint(id).take()))).is_err() {
                        break;
                    }
                    id += 1;
                }
            });
        }

        loop {
            let body = tokio::time::timeout(Duration::from_secs(30), read_packet(rd, true))
                .await
                .context("тайм-аут")??;
            let mut r = Reader::new(&body);
            let id = r.varint()?;
            self.on_packet(id, &mut r)?;
            self.module_inbox();
            self.admin_inbox();
            if !mode::sao() {
                self.ship_tick();
            }
        }
    }

    /// Ждёт MC189|Auth (до 15 с). Some(пакеты, пришедшие раньше) — вход разрешён; None — игрок выкинут.
    async fn auth(&mut self, rd: &mut BufReader<tokio::net::tcp::OwnedReadHalf>, name: &str, nonce: &[u8; 16]) -> Result<Option<Vec<Vec<u8>>>> {
        let deadline = tokio::time::Instant::now() + Duration::from_secs(15);
        let mut early = Vec::new();
        let ans = loop {
            let body = match tokio::time::timeout_at(deadline, read_packet(rd, true)).await {
                Ok(b) => b?,
                Err(_) => {
                    self.kick("§cВход только через лаунчер MC189 — обнови его и укажи пароль");
                    return Ok(None);
                }
            };
            let mut r = Reader::new(&body);
            if r.varint()? == 0x17 && r.string(20)? == "MC189|Auth" {
                break r.rest().to_vec();
            }
            if early.len() < 64 {
                early.push(body);
            }
        };
        if ans.len() != 32 {
            self.kick("§cУкажи пароль в лаунчере");
            return Ok(None);
        }
        let ok = tokio::task::block_in_place(|| {
            let mut acc = self.sh.accounts.lock().unwrap();
            match acc.key(name) {
                Some(key) => accounts::check(&key, nonce, name, &ans),
                None => {
                    let key: [u8; 32] = ans.try_into().unwrap();
                    let ok = acc.register(name, &key);
                    if ok {
                        println!("{name}: новый аккаунт");
                    }
                    ok
                }
            }
        });
        if !ok {
            println!("{name}: неверный пароль");
            self.kick("§cНеверный пароль. §fВыйди из аккаунта в лаунчере и войди заново");
            return Ok(None);
        }
        Ok(Some(early))
    }

    fn kick(&self, text: &str) {
        kick(&self.tx, text);
    }

    /// MC189|Skin от клиента: модель (u8: 0 — обычная, 1 — тонкие руки), скин PNG (u16 длина + байты),
    /// плащ PNG (u16 + байты, 0 — нет). Всем (и ему самому) уходит MC189|Skin: ник (строка) + то же самое.
    fn on_skin(&mut self, d: &[u8]) {
        if !skin_ok(d) {
            println!("eid {}: плохой скин ({} байт) — пропускаю", self.eid, d.len());
            return;
        }
        let body = {
            let mut ps = self.sh.players.lock().unwrap();
            let Some(p) = ps.get_mut(&self.eid) else { return };
            let body = Buf::packet(0x3F).string("MC189|Skin").string(&p.name).bytes(d).take();
            p.skin = Some(body.clone());
            if p.skin_override.is_some() {
                return; // модуль держит временный скин — свой покажем, когда он его вернёт
            }
            body
        };
        self.sh.broadcast(body, None);
    }

    fn leave(&self, name: &str, uuid: &[u8; 16]) {
        self.sh.ship_release(self.eid, "", false);
        {
            let mut st = self.sh.ships.lock().unwrap();
            st.pending_tp.remove(&self.eid);
            admin::forget(self.eid);
            st.nav.remove(&self.eid);
        }
        ui::gone(self.eid);
        lobby::forget(self.eid); // вне замков: модулю уходит menu_closed
        let gone = self.sh.players.lock().unwrap().remove(&self.eid);
        if let Some(p) = gone.as_ref().filter(|p| !is_test_bot(&p.name)) {
            accounts::save_profile(&p.name, &profile_of(p));
        }
        let removed = gone.is_some();
        if removed {
            modules::quit(self.eid);
            self.sh.broadcast(player_list_remove(uuid), None);
            self.sh.broadcast(Buf::packet(0x13).varint(1).varint(self.eid).take(), None);
            // временный скин (модуль) — вернуть у всех свой, иначе он останется у них и после перезахода
            if let Some(p) = gone.as_ref().filter(|p| p.skin_override.is_some()) {
                self.sh.broadcast(p.skin.clone().unwrap_or_else(|| Buf::packet(0x3F).string("MC189|Skin").string(&p.name).u8(0).u16(0).u16(0).take()), None);
            }
            // скрытый ник — убрать из команды (иначе ник того, кто зайдёт под этим именем, останется скрыт)
            if gone.as_ref().is_some_and(|p| p.nametag_hidden) {
                self.sh.broadcast(Buf::packet(0x3E).string(NAMETAG_TEAM).u8(4).varint(1).string(name).take(), None);
            }
            if let Some(t) = gone.as_ref().and_then(|p| role_team(&p.name, &p.style)) {
                self.sh.broadcast(Buf::packet(0x3E).string(&t).u8(1).take(), None);
            }
            self.sh.greet(name, false);
        }
    }

    /// Позиция/взгляд в МИРОВЫХ координатах: сохранить, разослать, сдвинуть окно при подходе к краю.
    fn moved(&mut self, pos: Option<(f64, f64, f64)>, look: Option<(f32, f32)>) {
        let (x, y, z, yaw) = {
            let mut ps = self.sh.players.lock().unwrap();
            let Some(p) = ps.get_mut(&self.eid) else { return };
            if let Some((x, y, z)) = pos {
                if x.is_finite() && y.is_finite() && z.is_finite() {
                    p.x = x;
                    p.y = y;
                    p.z = z;
                }
            }
            if let Some((yaw, pitch)) = look {
                // NaN/бесконечность от подделанного клиента не принимаем (корабль перед игроком, броски предметов)
                if yaw.is_finite() && pitch.is_finite() {
                    p.yaw = yaw % 360.0;
                    p.pitch = pitch.clamp(-90.0, 90.0);
                }
            }
            (p.x, p.y, p.z, p.yaw)
        };
        if self.tall && self.wid == SPACE {
            let far = self.rocks_at.map_or(true, |(a, b, c)| (a - x).powi(2) + (b - y).powi(2) + (c - z).powi(2) > ROCKS_RESEND * ROCKS_RESEND);
            if far || self.rocks_stale.replace(false) {
                self.rocks_at = Some((x, y, z));
                let m = rocks_msg(&self.sh.worlds[SPACE].lock().unwrap(), x, y, z);
                self.send_after_view_in(Some(SPACE), m);
            }
        }
        self.planet_maps(x, y, z);
        // sao: под плоским миром (он от 0) — пустота на сотню тысяч блоков
        if y < if mode::sao() { -20.0 } else { (MIN_Y - 64) as f64 } && self.pending_xz.is_none() {
            return self.go_hub();
        }
        if let Some(r) = planet_world::planet_of(self.wid).filter(|_| y < planet_world::FALL_Y as f64 && self.ship.is_none()) {
            // выпал под мир планеты: на поверхность этого столбца
            let sy = planet_world::stand_in(&self.sh.worlds[self.wid].lock().unwrap(), r, x, z);
            self.msg("§7Ты выпал из мира — на поверхность");
            return self.teleport_world(x, sy, z, yaw, 0.0);
        }
        if self.wid == BUILD && y < 0.0 && self.ship.is_none() {
            // мир построек: под полом пустота — обратно на пол
            let (bx, by, bz) = BUILD_SPAWN;
            return self.teleport_world(bx, by, bz, 0.0, 0.0);
        }
        let me = self.eid;
        {
            let ps = self.sh.players.lock().unwrap();
            let p = &ps[&me];
            for (id, v) in ps.iter() {
                if *id != me && v.wid == p.wid {
                    send(&v.tx, teleport(me, p, v.view(p.x, p.z)));
                }
            }
        }
        if look.is_some() {
            self.sh.broadcast_world(self.wid, head_look(self.eid, yaw), Some(self.eid));
        }
        if pos.is_some() {
            self.wrap_resync(x, z);
        }
        if pos.is_some() {
            // клиентский Y у края окна → сдвигаем окно
            let cy = y - self.wy as f64;
            let settled = self.pending_y.is_none() && self.client_wy == self.wy;
            if self.tall {
                // окно 2048: сдвиг редкий — когда до края меньше 512 блоков
                if settled && (cy < 512.0 || cy > (self.ch - 512) as f64) {
                    let nw = window_for_h(y, self.ch);
                    let k = (nw - self.wy) / 16;
                    if k != 0 && k.abs() < self.ch / 16 {
                        self.tall_shift(nw, y);
                    } else if k != 0 {
                        let yaw = self.sh.players.lock().unwrap().get(&self.eid).map(|p| p.yaw).unwrap_or(0.0);
                        return self.teleport_world_ex(x, y, z, yaw, 0.0, true);
                    }
                }
                self.update_view(x, z, false);
                self.tall_extend(y - self.wy as f64);
                self.height_bar(y, false);
                return;
            }
            if self.seamless {
                // держим игрока в середине окна (≥100 блоков видно вверх и вниз), шаг — целые секции
                if settled && (cy < 100.0 || cy > 172.0) {
                    let nw = window_for(y);
                    let k = (nw - self.wy) / 16;
                    if k != 0 && k.abs() < 16 {
                        self.seamless_shift(nw, y);
                    } else if k != 0 {
                        self.shift_window(nw, y);
                    }
                }
            } else if settled && (cy < 48.0 || cy > 208.0) {
                let nw = window_for(y);
                if nw != self.wy {
                    self.shift_window(nw, y);
                }
            }
            self.update_view(x, z, false);
            self.height_bar(y, false);
        }
    }

    /// Сдвиг окна: игрок остаётся на месте в мире, клиент получает новый Y и перерисованные столбцы.
    fn shift_window(&mut self, nw: i32, y: f64) {
        self.wy = nw;
        if let Some(p) = self.sh.players.lock().unwrap().get_mut(&self.eid) {
            p.wy = nw;
        }
        let cy = y - nw as f64;
        // X, Z и поворот — относительные (0), Y — абсолютный в новом окне
        self.send(Buf::packet(0x08).f64(0.0).f64(cy).f64(0.0).f32(0.0).f32(0.0).i8(0x1D).take());
        self.pending_y = Some(cy);
        self.pending_xz = None;
        if self.seamless {
            self.send(Buf::packet(0x3F).string("MC189|Win").i32(nw).take());
        }
        let (x, z) = {
            let ps = self.sh.players.lock().unwrap();
            let p = &ps[&self.eid];
            (p.x, p.z)
        };
        self.update_view(x, z, true);
        let me = self.eid;
        let others: Vec<Vec<u8>> = {
            let ps = self.sh.players.lock().unwrap();
            let Some(mep) = ps.get(&me) else { return };
            ps.iter().filter(|(id, p)| **id != me && p.wid == self.wid).map(|(id, p)| teleport(*id, p, mep.view(p.x, p.z))).collect()
        };
        for b in others {
            self.send(b);
        }
        self.height_bar(y, true);
    }

    /// Бесшовный сдвиг: клиент сам переносит у себя всё на k секций, сервер досылает только новые секции.
    fn seamless_shift(&mut self, nw: i32, y: f64) {
        let k = (nw - self.wy) / 16;
        self.wy = nw;
        if let Some(p) = self.sh.players.lock().unwrap().get_mut(&self.eid) {
            p.wy = nw;
        }
        self.send(Buf::packet(0x3F).string("MC189|Shift").i32(k).i32(nw).take());
        // освободившиеся секции окна: сверху при k>0, снизу при k<0
        let idx: Vec<usize> = if k > 0 { (16 - k as usize..16).collect() } else { (0..(-k) as usize).collect() };
        let mut cols: Vec<(i32, i32)> = self.view.iter().copied().collect();
        cols.sort_by_key(|c| (c.0 - self.center.0).pow(2) + (c.1 - self.center.1).pow(2));
        let bodies: Vec<Vec<u8>> = {
            let w = self.sh.worlds[self.wid].lock().unwrap();
            cols.iter().map(|&(cx, cz)| sections_packet(&w, cx, cz, nw >> 4, &idx)).collect()
        };
        for b in bodies {
            self.send(b);
        }
        let me = self.eid;
        let others: Vec<Vec<u8>> = {
            let ps = self.sh.players.lock().unwrap();
            let Some(mep) = ps.get(&me) else { return };
            ps.iter().filter(|(id, p)| **id != me && p.wid == self.wid).map(|(id, p)| teleport(*id, p, mep.view(p.x, p.z))).collect()
        };
        for b in others {
            self.send(b);
        }
        self.height_bar(y, true);
    }

    /// Высокий клиент: сдвиг окна на k секций — клиент переносит всё у себя (кольцо отрисовки сохраняется).
    fn tall_shift(&mut self, nw: i32, y: f64) {
        let k = (nw - self.wy) / 16;
        self.wy = nw;
        if let Some(p) = self.sh.players.lock().unwrap().get_mut(&self.eid) {
            p.wy = nw;
        }
        {
            // номера секций в ещё не посланных столбцах считаются от нового окна — вместе со Shift, под замком очереди
            let mut st = self.stream.lock();
            st.shift_base(nw >> 4);
            st.send(Buf::packet(0x3F).string("MC189|Shift").i32(k).i32(nw).take());
        }
        let top = self.ch / 16 - 1;
        self.sent_lo = (self.sent_lo - k).max(0);
        self.sent_hi = (self.sent_hi - k).min(top);
        let me = self.eid;
        let others: Vec<Vec<u8>> = {
            let ps = self.sh.players.lock().unwrap();
            let Some(mep) = ps.get(&me) else { return };
            ps.iter().filter(|(id, p)| **id != me && p.wid == self.wid).map(|(id, p)| teleport(*id, p, mep.view(p.x, p.z))).collect()
        };
        for b in others {
            self.send(b);
        }
        self.tall_extend(y - nw as f64);
        self.height_bar(y, true);
    }

    /// Высокий клиент: досылка слоёв, вошедших в вертикальную дальность (во все столбцы).
    /// Вертикальная дальность в секциях.
    fn vvd(&self) -> i32 {
        if self.vrd > 0 { self.vd.min(self.vrd) } else { self.vd }
    }

    /// Слои (номера секций клиента), которые нужны при клиентском Y = cy: ±вертикальная дальность; в мире планеты
    /// над рельефом — от полосы поверхности (её видно и с высоты входа), а глубже неё (пещеры до 300 блоков вниз,
    /// дороже всего в генерации и невидимые сверху) — только когда игрок сам спустился к ней.
    fn want_layers(&self, cy: f64) -> (i32, i32) {
        let vvd = self.vvd();
        let top = self.ch / 16 - 1;
        let cs = (cy.floor() as i32) >> 4;
        let (mut lo, mut hi) = (cs - vvd, cs + vvd);
        if let Some(r) = planet_world::planet_of(self.wid) {
            let (band_lo, band_hi) = planet_world::get(r).surface_band();
            let base = self.wy >> 4;
            let (band_lo, band_hi) = (band_lo - base, band_hi - base);
            if cs >= band_lo + 2 {
                lo = band_lo;
                hi = hi.max(band_hi);
            }
        }
        (lo.max(0), hi.min(top))
    }

    /// Слои в вертикальной дальности — во все столбцы обзора, каким их ещё не слали. `sent_lo..=sent_hi` — нужные
    /// сейчас (с ними идут новые столбцы); что у каждого столбца уже есть, помнит очередь (`stream::State::want_range`):
    /// ушедшие из дальности слои не шлются новым столбцам, а вернувшиеся — тем, у кого они уже есть.
    fn tall_extend(&mut self, cy: f64) {
        if !self.tall {
            return;
        }
        let (lo, hi) = self.want_layers(cy);
        if (lo, hi) == (self.sent_lo, self.sent_hi) {
            return;
        }
        self.sent_lo = lo;
        self.sent_hi = hi;
        if hi < lo {
            return;
        }
        let base = self.wy >> 4;
        let mut st = self.stream.lock();
        let mut any = false;
        for &c in &self.view {
            any |= st.want_range(c, base + lo, base + hi);
        }
        drop(st);
        if any {
            self.stream.kick();
        }
    }

    /// Сообщение высокому клиенту после того, как ему ушли ближние столбцы (ARRIVED перехода: белый спадает, когда
    /// вокруг уже есть земля). Не высокому — сразу.
    fn send_after_view(&self, body: Vec<u8>) {
        self.send_after_view_in(None, body);
    }

    /// То же для сообщений одного мира (двойники глыб, тела неба): сменил мир раньше — не отправляется
    /// (docs/FAST-START.md Б3: карты планет, Rocks и Bodies — после 5×5 ближних столбцов, не перед ними).
    fn send_after_view_in(&self, wid: Option<usize>, body: Vec<u8>) {
        if self.tall {
            self.stream.lock().send_after_near_in(4, wid, body);
            self.stream.kick();
        } else {
            self.send(body);
        }
    }

    /// Перенос в мировые координаты (команды).
    fn teleport_world(&mut self, x: f64, y: f64, z: f64, yaw: f32, pitch: f32) {
        self.teleport_world_ex(x, y, z, yaw, pitch, false)
    }

    /// force — пересобрать окно, даже если его низ не изменился (вход в высокий режим).
    fn teleport_world_ex(&mut self, x: f64, y: f64, z: f64, yaw: f32, pitch: f32, force: bool) {
        self.air_top = None; // телепорт — не падение
        let (ox, oy, oz) = self.cur_pos();
        let far = (x - ox).powi(2) + (y - oy).powi(2) + (z - oz).powi(2) > 16.0 * 16.0;
        let mut nw = window_for_h(y, self.ch);
        if self.tall && !force && nw != self.wy {
            // высокий клиент в том же мире: окно 2048 — если цель в нём с тем же запасом, что при ходьбе, окно не
            // трогаем; иначе сдвиг (клиент переносит всё у себя), а пересборка всего вида — только при прыжке дальше окна
            let cy = y - self.wy as f64;
            if (512.0..=(self.ch - 512) as f64).contains(&cy) {
                nw = self.wy;
            } else if ((nw - self.wy) / 16).abs() < self.ch / 16 {
                self.tall_shift(nw, y);
            }
        }
        let moved_window = nw != self.wy || force;
        self.wy = nw;
        if let Some(p) = self.sh.players.lock().unwrap().get_mut(&self.eid) {
            p.wy = nw;
            // позиция — сразу: образы других игроков и предметов ниже считаются от нового места
            if x.is_finite() && y.is_finite() && z.is_finite() {
                (p.x, p.y, p.z) = (x, y, z);
                (p.yaw, p.pitch) = (yaw, pitch);
            }
        }
        let cy = y - nw as f64;
        if self.tall {
            // MC189|Win — только когда окно пересобирается: клиент по нему выбрасывает всё, что ждёт в очереди,
            // и забывает высоты столбцов (раньше Win при каждом телепорте оставлял дыры навсегда)
            if moved_window {
                let mut st = self.stream.lock();
                st.reset(self.wid, nw >> 4, self.ch >> 4);
                st.send(Buf::packet(0x3F).string("MC189|Win").i32(nw).i32(self.ch).take());
            }
        } else if self.seamless {
            self.send(Buf::packet(0x3F).string("MC189|Win").i32(nw).i32(self.ch).take());
        }
        if self.tall {
            // сперва земля вокруг цели, потом перенос (stream.rs); MC189|Tp — клиенту: разобрать её немедленно
            let tp = Buf::packet(0x3F).string("MC189|Tp").i32((x.floor() as i32) >> 4).i32((z.floor() as i32) >> 4).take();
            let st = &mut self.stream.lock();
            if far {
                st.send(Buf::packet(0x3F).string("MC189|TpSoon").take()); // снимок экрана для плавного перехода
            }
            st.hold_tp(vec![tp, position_look(x, cy, z, yaw, pitch)]);
        } else {
            self.send(position_look(x, cy, z, yaw, pitch));
        }
        self.pending_y = Some(cy);
        self.pending_xz = Some((x, z));
        self.pending_at = std::time::Instant::now();
        if moved_window {
            if self.tall {
                let (lo, hi) = self.want_layers(cy);
                self.sent_lo = lo;
                self.sent_hi = hi;
            }
            self.center = (i32::MAX, 0);
            self.update_view(x, z, true);
            let me = self.eid;
            let others: Vec<Vec<u8>> = {
                let ps = self.sh.players.lock().unwrap();
                match ps.get(&me) {
                    Some(mep) => ps.iter().filter(|(id, p)| **id != me && p.wid == self.wid).map(|(id, p)| teleport(*id, p, mep.view(p.x, p.z))).collect(),
                    None => Vec::new(),
                }
            };
            for b in others {
                self.send(b);
            }
            self.reposition_drops();
        }
        if far && !force {
            self.reappear(); // у других — сразу на новом месте, а не перелёт через карту
        }
        self.moved(Some((x, y, z)), Some((yaw, pitch)));
        if self.tall {
            self.stream.lock().arm_tp();
            self.stream.kick();
        }
        self.height_bar(y, true);
    }

    /// Телепорт в том же мире: у других игроков убрать меня и показать заново уже на новом месте.
    fn reappear(&self) {
        let me = self.eid;
        let ps = self.sh.players.lock().unwrap();
        let Some(mep) = ps.get(&me) else { return };
        for (_, p) in ps.iter().filter(|(id, p)| **id != me && p.wid == mep.wid) {
            send(&p.tx, Buf::packet(0x13).varint(1).varint(me).take());
            send(&p.tx, spawn_player(me, mep, p.view(mep.x, mep.z)));
            send(&p.tx, head_look(me, mep.yaw));
            for b in survival::equipment(me, mep) {
                send(&p.tx, b);
            }
            send(&p.tx, survival::offhand_equipment(me, mep.inv.offhand));
        }
    }

    /// Надпись высоты над хотбаром убрана по просьбе юзера (5 дек); вызовы оставлены — вернуть легко.
    fn height_bar(&mut self, _y: f64, _force: bool) {}

    /// Пакет движения со старого места (телепорт ещё не подтверждён) — не верить. Клиент подтверждает ровно той
    /// точкой, что послана; не подтвердил за 10 с — послать ещё раз.
    fn stale_move(&mut self, x: f64, cy: f64, z: f64, is_poslook: bool) -> bool {
        let (Some((px, pz)), Some(py)) = (self.pending_xz, self.pending_y) else { return false };
        if is_poslook && (x - px).abs() < 0.01 && (z - pz).abs() < 0.01 && (cy - py).abs() < 0.01 {
            return false;
        }
        if self.pending_at.elapsed() > Duration::from_secs(10) {
            self.pending_at = std::time::Instant::now();
            let (yaw, pitch) = self.look();
            self.send(position_look(px, py, pz, yaw, pitch));
        }
        true
    }

    /// Y из пакета клиента → мировой Y. None — не верить (ждём подтверждения сдвига окна).
    fn client_y(&mut self, cy: f64, is_poslook: bool) -> Option<f64> {
        if let Some(want) = self.pending_y {
            if is_poslook && (cy - want).abs() < 0.01 {
                self.pending_y = None;
                self.pending_xz = None;
                self.client_wy = self.wy;
            } else {
                return None;
            }
        }
        Some(cy + self.client_wy as f64)
    }

    /// Клиент высокого мира: окно TALL_H, все столбцы заново нашими пакетами.
    fn enter_tall(&mut self) {
        self.tall = true;
        self.ch = TALL_H;
        let (yaw, pitch) = {
            let mut ps = self.sh.players.lock().unwrap();
            match ps.get_mut(&self.eid) {
                Some(p) => {
                    p.tall = true;
                    p.ch = TALL_H;
                    (p.yaw, p.pitch)
                }
                None => (0.0, 0.0),
            }
        };
        let (x, y, z) = self.cur_pos();
        self.send(world_msg(self.wid));
        self.send_env(self.wid);
        println!("клиент высокого мира: eid {}, дальность {}, по вертикали {}", self.eid, self.vd, self.vvd());
        self.teleport_world_ex(x, y, z, yaw, pitch, true);
        // тела неба и карты планет — после ближних столбцов (их уже поставил в очередь teleport_world_ex)
        if space_sky(self.wid) {
            self.send_after_view_in(Some(self.wid), bodies_msg());
        }
        self.planet_maps(x, y, z);
    }

    /// /planet list | tp <имя> (право planet.admin): девять миров планет (docs/PLANETS-V3.md C.6).
    fn planet_command(&mut self, args: &[&str]) {
        match args.first().copied() {
            Some("list") => {
                for p in planet_world::all() {
                    self.msg(&format!("§7{} — {} (мир {}, размер {}×{}, высота поверхности ~{})", p.name, p.t.title(), planet_world::planet_wid(p.rank), p.w, p.w, planet_world::Y0));
                }
            }
            Some("tp") => {
                let Some(r) = args.get(1).and_then(|n| planet_world::by_name(n)) else {
                    return self.msg("§c/planet tp <имя> — названия в /planet list");
                };
                let (x, y, z) = planet_world::get(r).landing();
                let nw = planet_world::planet_wid(r);
                self.ship_drop();
                self.msg(&format!("§aТелепорт: {}", planet_world::title(r)));
                if nw == self.wid {
                    self.teleport_world(x, y, z, 0.0, 0.0);
                } else {
                    self.world_change(nw, (x, y, z, 0.0, 0.0));
                }
            }
            _ => self.msg("§7/planet list — миры планет, /planet tp <имя> — на поверхность"),
        }
    }

    /// На станцию-хаб (другой мир — переходом).
    /// Перейти на сервер режима id через прокси: клиент переподключится сам (docs/BRIDGE.md).
    fn transfer(&mut self, id: &str) {
        println!("{}: переход → {id}", self.name);
        self.send(bridge::transfer_packet(id));
    }

    /// Перейти в режим на 1.21.11: адрес и одноразовый пропуск клиенту (MC189|Dual).
    fn dual(&mut self, id: &str) {
        if !self.caps_dual {
            return self.msg("§eРежим на 1.21.11 работает в Cadance для Windows. §fПерезапусти лаунчер — он обновится сам.");
        }
        let t = match dual::target(id) {
            Ok(t) => t,
            Err(e) => {
                println!("{}: dual {id}: {e}", self.name);
                return self.msg(&format!("§cРежим «{id}» сейчас недоступен"));
            }
        };
        match dual::ticket(&self.name) {
            Ok(ticket) => {
                println!("{}: переход в режим {id} (1.21.11, {}:{})", self.name, t.host, t.port);
                let m = dual::message(id, &t, &ticket);
                self.send(Buf::packet(0x3F).string("MC189|Dual").bytes(m.as_bytes()).take());
            }
            Err(e) => {
                println!("{}: dual {id}: пропуск: {e}", self.name);
                self.msg(&format!("§cРежим «{id}» сейчас недоступен"));
            }
        }
    }

    fn go_hub(&mut self) {
        let (w, x, y, z, yaw) = hub();
        if w != self.wid && w < self.sh.worlds.len() {
            self.switch_world(w);
        }
        self.teleport_world(x, y, z, yaw, 0.0);
    }

    /// Переход в другой мир: у всех исчезнуть, столбцы выгрузить, появиться в точке нового мира.
    fn switch_world(&mut self, nw: usize) {
        if mode::sao() && nw != EARTH {
            return self.msg(SAO_OFF_MSG);
        }
        if nw == self.wid {
            return self.msg("§7Ты уже здесь");
        }
        let h = hub();
        let (x, y, z) = if nw == h.0 { (h.1, h.2, h.3) } else if nw == SPACE { SPACE_SPAWN } else if nw == BUILD { BUILD_SPAWN } else { SPAWN };
        if self.go_world(nw, (x, y, z, if nw == h.0 { h.4 } else { 0.0 }, 0.0)) && nw == EARTH && !mode::sao() {
            self.msg("§aЗемля (только для проверок). В космос — /space");
        }
    }

    /// Переход в другой мир сразу в точку at (x, y, z, yaw, pitch) — /tp к игроку или точке, /ship tp, возврат из
    /// мира построек: столбцы грузятся один раз и только у цели (не у точки появления мира). false — нельзя.
    fn go_world(&mut self, nw: usize, at: (f64, f64, f64, f32, f32)) -> bool {
        if mode::sao() && world::world_kind(nw) != world::WorldKind::Map && nw != EARTH {
            self.msg(SAO_OFF_MSG);
            return false;
        }
        if nw == BUILD && !self.can("build") {
            self.msg("§cВ мир построек — только с правом build");
            return false;
        }
        self.ship_drop();
        self.world_change(nw, at);
        true
    }

    /// Общая часть смены мира (docs/PLANETS-V3.md E.5): у всех исчезнуть, столбцы выгрузить, появиться в точке `at`
    /// (x, y, z, yaw, pitch) мира nw; игроки, корабли, метки и предметы нового мира. Корабль не трогает и прав
    /// не проверяет — это дело обёрток (switch_world; вход на планету кораблём).
    fn world_change(&mut self, nw: usize, at: (f64, f64, f64, f32, f32)) {
        self.world_change_ex(nw, at, Vec::new())
    }

    /// Клиенту v3 в мире планеты — MC189|Planet ENV (docs/PLANETS-V3.md E.4).
    fn send_env(&self, wid: usize) {
        if let Some(r) = planet_world::planet_of(wid).filter(|_| self.planet_client) {
            self.send(planet_transit::env_msg(r));
        }
    }

    /// То же, и сообщения pre — после MC189|World (и ENV) и перед телепортом: COMMIT или WARP_JUMP при входе на
    /// планету кораблём (ships.rs planet_switch).
    fn world_change_ex(&mut self, nw: usize, at: (f64, f64, f64, f32, f32), pre: Vec<Vec<u8>>) {
        let old_wid = self.wid;
        let me = self.eid;
        let old: Vec<i32> = {
            let ps = self.sh.players.lock().unwrap();
            ps.iter().filter(|(id, p)| **id != me && p.wid == self.wid).map(|(id, _)| *id).collect()
        };
        self.sh.broadcast_world(self.wid, Buf::packet(0x13).varint(1).varint(me).take(), Some(me));
        if !old.is_empty() {
            let mut b = Buf::packet(0x13);
            b.varint(old.len() as i32);
            for id in &old {
                b.varint(*id);
            }
            self.send(b.take());
        }
        let cols: Vec<(i32, i32)> = self.view.drain().collect();
        if self.tall {
            // очередь досылки старого мира — в сторону (новый мир пересоберёт её в teleport_world_ex)
            let mut st = self.stream.lock();
            let (wy, ch) = (self.wy, self.ch);
            st.reset(nw, wy >> 4, ch >> 4);
            for k in cols {
                st.send(Buf::packet(0x3F).string("MC189|Unl").i32(k.0).i32(k.1).take());
            }
        } else {
            for k in cols {
                self.send(unload_packet(k.0, k.1));
            }
        }
        self.center = (i32::MAX, 0);
        self.sent_lo = 0;
        self.sent_hi = -1;
        self.close_chest(true);
        self.wid = nw;
        self.edit_world_changed();
        self.rocks_at = None;
        self.wrap_at = None; // образы нового мира считаются от точки появления (ship_sync, send_marks, send_drops ниже)
        // мир и (для мира построек) инвентарь/режим — одним замком: автосохранение не увидит смесь
        let sh = self.sh.clone();
        let gm = match sh.players.lock().unwrap().get_mut(&me) {
            Some(p) => {
                let gm = self.build_swap(p, nw);
                p.wid = nw;
                gm
            }
            None => None,
        };
        if self.tall {
            self.send(world_msg(nw));
            if space_sky(nw) {
                self.send(bodies_msg());
            }
            self.send_env(nw);
        }
        let t = self.sh.ticks.load(Ordering::Relaxed);
        self.send(Buf::packet(0x03).i64(t).i64(if space_sky(nw) { -6000 } else { admin::tod(t) }).take());
        // погода (admin.rs): в космосе дождя нет — выключить, на земле — как у всех
        self.send(admin::weather_packet(nw).unwrap_or_else(|| Buf::packet(0x2B).u8(1).f32(0.0).take()));
        for m in pre {
            self.send(m);
        }
        self.teleport_world_ex(at.0, at.1, at.2, at.3, at.4, true);
        // игроки нового мира ↔ я
        {
            let ps = self.sh.players.lock().unwrap();
            if let Some(mep) = ps.get(&me) {
                self.send(parts_meta(me, mep.parts)); // новая сущность игрока у клиента — части скина заново
                for (id, p) in ps.iter() {
                    if *id != me && p.wid == nw {
                        self.send(spawn_player(*id, p, mep.view(p.x, p.z)));
                        for b in survival::equipment(*id, p) {
                            self.send(b);
                        }
                        self.send(survival::offhand_equipment(*id, p.inv.offhand));
                        send(&p.tx, spawn_player(me, mep, p.view(mep.x, mep.z)));
                        for b in survival::equipment(me, mep) {
                            send(&p.tx, b);
                        }
                        send(&p.tx, survival::offhand_equipment(me, mep.inv.offhand));
                    }
                }
            }
        }
        if !mode::sao() {
            self.ship_sync(Some(old_wid));
            self.send_marks();
        }
        self.send_drops();
        if let Some(gm) = gm {
            self.send_build_state(gm, nw == BUILD);
        }
        let (x, y, z) = (at.0, at.1, at.2);
        self.planet_maps(x, y, z);
    }

    /// Клиенту v3 — карты планет (MAP, docs/PLANETS-V3.md D.3/E.4): в космосе малые всем планетам и большая ближе
    /// 5000 к модели, в мире планеты — большая её. Готовые сообщения из фонового кэша (пока не собраны — в другой раз).
    fn planet_maps(&mut self, x: f64, y: f64, z: f64) {
        if !self.tall || !self.planet_client {
            return;
        }
        let here = planet_world::planet_of(self.wid);
        if here.is_none() && self.wid != SPACE {
            return;
        }
        for rank in 0..planet_world::PLANET_COUNT {
            let s = (self.wid == SPACE).then(|| {
                let (c, r) = planet_transit::body(rank);
                space::shell_s(c, r, [x, y, z])
            });
            let Some(n) = planet_transit::map_want(rank, here, s, self.maps_sent[rank]) else { continue };
            if let Some(m) = planet_transit::map_cached(rank, n) {
                self.maps_sent[rank] = n;
                self.send_after_view(m.to_vec());
            }
        }
    }

    /// Замкнутый мир: предметы, стоящие корабли и метки посланы один раз — в образе у тогдашнего места. Ушёл дальше
    /// wrap::RESYNC — переслать те, чей ближайший образ сменился (иначе после облёта мира клиент рисует их за W).
    fn wrap_resync(&mut self, x: f64, z: f64) {
        if wrap::period(self.wid).is_none() {
            self.wrap_at = None;
            return;
        }
        let Some(old) = self.wrap_at else {
            self.wrap_at = Some((x, z));
            return;
        };
        if !wrap::resync_due(self.wid, old, (x, z)) {
            return;
        }
        self.wrap_at = Some((x, z));
        self.rewrap_drops(old, (x, z));
        self.rewrap_ships(old, (x, z));
    }

    fn cur_pos(&self) -> (f64, f64, f64) {
        let ps = self.sh.players.lock().unwrap();
        ps.get(&self.eid).map(|p| (p.x, p.y, p.z)).unwrap_or(SPAWN)
    }

    /// Установка блока / правый клик (0x08). item — что в руке (в выживании — по серверу).
    fn on_place(&mut self, r: &mut Reader, x: i32, y: i32, z: i32, face: u8, item: Option<inventory::Item>) -> Result<()> {
        if item.is_some_and(|i| i.0 == edit::WAND) && self.can_select() {
            if face <= 5 && !self.edit_brush_click(x, y, z) { self.wand_click(false, x, y, z); }
            self.resync_block(x, y, z);
            return Ok(());
        }
        // окна блоков (верстак, ремонт, сундук, печь) — только в досягаемости; далёкий блок не читаем (не генерируем мир по чужим координатам)
        let near = chest::in_reach(self.wid, self.cur_pos(), x, y, z);
        // правый клик по калитке или люку открывает/закрывает (с Shift — как обычно, ставим блок рядом)
        let (sneak, yaw0) = self.sh.players.lock().unwrap().get(&self.eid).map_or((false, 0.0), |p| (p.sneaking, p.yaw));
        let hit = if near { self.sh.worlds[self.wid].lock().unwrap().get(x, y, z) } else { 0 };
        // регион (ABI 13): нажать на блок — вопрос модулю; запретил — клиент мог открыть дверь у себя, вернуть как было
        if !sneak && self.gamemode < 3 && !self.dead {
            use mc189_module_api::guard as g;
            let id = hit >> 4;
            let act = if id == 58 || id == repair::BLOCK {
                g::WORK
            } else if chest::is_container(id) || matches!(id, 61 | 62) {
                g::CHEST
            } else if placing::clicked(hit).is_some() || matches!(placing::kind(id), Some(blocks::Kind::Gate | blocks::Kind::Trapdoor | blocks::Kind::Door | blocks::Kind::Button)) {
                g::USE
            } else {
                0
            };
            if act != 0 && !self.may(act, (x as f64, y as f64, z as f64), hit as i32, "") {
                for dy in -1..=1 {
                    self.resync_block(x, y + dy, z);
                }
                return Ok(());
            }
        }
        if !sneak && hit >> 4 == 58 && self.gamemode < 3 && !self.dead {
            self.open_table();
            return Ok(());
        }
        if !sneak && hit >> 4 == repair::BLOCK && self.gamemode < 3 && !self.dead {
            self.open_repair();
            return Ok(());
        }
        if !sneak && chest::is_container(hit >> 4) && self.gamemode < 3 && !self.dead {
            self.open_chest(x, y, z); // сундук или бочка
            return Ok(());
        }
        if !sneak && matches!(hit >> 4, 61 | 62) && self.gamemode < 3 && !self.dead {
            self.open_furnace(x, y, z);
            return Ok(());
        }
        // с Shift блок не открывается, а ставится рядом — если в руке что-то есть (как у игры)
        let sneak = sneak && item.is_some();
        if let Some(kind) = placing::kind(hit >> 4) {
            if !sneak && matches!(kind, blocks::Kind::Gate | blocks::Kind::Trapdoor) && self.gamemode < 3 {
                if let Some(m) = blocks::toggle_meta(kind, hit & 15, yaw0) {
                    self.set_block(x, y, z, block(hit >> 4, m));
                    return Ok(());
                }
            }
            // дверь: переключаем открытость у нижней половинки, даже если кликнули по верхней
            if !sneak && kind == blocks::Kind::Door && self.gamemode < 3 {
                let ly = if hit & 8 != 0 { y - 1 } else { y };
                let low = self.sh.worlds[self.wid].lock().unwrap().get(x, ly, z);
                if low >> 4 == hit >> 4 && low & 8 == 0 {
                    if let Some(m) = blocks::toggle_meta(kind, low & 15, yaw0) {
                        self.set_block(x, ly, z, block(low >> 4, m));
                    }
                }
                return Ok(());
            }
            // кнопка: нажата на 20 тиков (камень) / 30 (дерево), потом сама отпускается
            if !sneak && kind == blocks::Kind::Button && self.gamemode < 3 {
                if let Some(m) = blocks::press_meta(hit & 15) {
                    let pressed = block(hit >> 4, m);
                    self.set_block(x, y, z, pressed);
                    let (sh, wid) = (self.sh.clone(), self.wid);
                    let ms = if hit >> 4 == 77 || blocks::name(hit >> 4).is_some_and(|n| n.contains("blackstone")) { 1000 } else { 1500 };
                    tokio::spawn(async move {
                        tokio::time::sleep(Duration::from_millis(ms)).await;
                        let now = sh.worlds[wid].lock().unwrap().get(x, y, z);
                        if now == pressed {
                            apply_block(&sh, wid, x, y, z, block(pressed >> 4, (pressed & 15) & !8), None);
                        }
                    });
                } else {
                    self.resync_block(x, y, z);
                }
                return Ok(());
            }
        }
        // рычаг, повторитель, окно игры (наковальня, стол чар…) — клик забирает блок, рядом не ставим
        if !sneak && self.gamemode < 3 {
            if let Some(now) = placing::clicked(hit) {
                if now != hit && self.gamemode < 2 {
                    self.set_block(x, y, z, now);
                } else {
                    self.resync_block(x, y, z);
                }
                return Ok(());
            }
        }
        let (tx, ty, tz) = match face {
            0 => (x, y - 1, z),
            1 => (x, y + 1, z),
            2 => (x, y, z - 1),
            3 => (x, y, z + 1),
            4 => (x - 1, y, z),
            _ => (x + 1, y, z),
        };
        // точка клика внутри клетки (0..15 → 0..1)
        let _hx = r.u8().unwrap_or(8);
        let hy = r.u8().unwrap_or(8) as f32 / 16.0;
        let own = item.and_then(|(id, _, _, _)| blocks::get(id as u16));
        let placeable = matches!(item, Some((id, _, _, _)) if (1..256).contains(&id)) || own.is_some();
        let (clicked, target) = {
            let w = self.sh.worlds[self.wid].lock().unwrap();
            (w.get(x, y, z), w.get(tx, ty, tz) >> 4)
        };
        let replaceable = matches!(target, 0 | 8 | 9 | 10 | 11 | 31 | 78);
        let yaw = self.sh.players.lock().unwrap().get(&self.eid).map_or(0.0, |p| p.yaw);
        // голова: на пол или на стену, с картинкой (heads.rs); в 1.8.9 у блока 144 есть сущность — её шлём сами
        if let Some(it) = item.filter(|it| it.0 == heads::ITEM && (0..=4).contains(&it.2)) {
            // творческий: клиент мог прислать голову без картинки — тогда она из инвентаря на сервере
            let it = match self.inv.held(self.held) {
                Some(h) if it.3 == 0 && h.0 == it.0 && h.2 == it.2 => h,
                _ => it,
            };
            let free = {
                let w = self.sh.worlds[self.wid].lock().unwrap();
                matches!(w.get(tx, ty, tz) >> 4, 0 | 8 | 9 | 10 | 11 | 31 | 78)
            };
            match heads::place(face, yaw).filter(|_| free && self.gamemode < 2 && (MIN_Y..=MAX_Y).contains(&ty)) {
                Some((meta, rot)) => {
                    self.place_counted(tx, ty, tz, block(heads::BLOCK, meta));
                    if self.sh.worlds[self.wid].lock().unwrap().get(tx, ty, tz) == block(heads::BLOCK, meta) {
                        heads::placed(&self.sh, (self.wid, tx, ty, tz), (it.2 as u8, if it.2 == heads::PLAYER { it.3 } else { 0 }, rot));
                    }
                }
                None => {
                    self.resync_block(tx, ty, tz);
                    self.resync_block(x, y, z);
                }
            }
            return Ok(());
        }
        // табличка 26.3: стоячая/висячая или настенная — по грани клика; потом редактор текста (signs.rs)
        if let Some((sid, _, _, _)) = item.filter(|it| signs::kind(it.0 as u16).is_some()) {
            let free = {
                let w = self.sh.worlds[self.wid].lock().unwrap();
                matches!(w.get(tx, ty, tz) >> 4, 0 | 8 | 9 | 10 | 11 | 31 | 78)
            };
            match signs::place(sid as u16, face, yaw).filter(|_| free && self.gamemode < 2 && (MIN_Y..=MAX_Y).contains(&ty)) {
                Some((bid, meta)) => {
                    self.place_counted(tx, ty, tz, block(bid, meta));
                    self.resync_block(tx, ty, tz); // клиент нарисовал стоячую и там, где нужна настенная
                    if self.sh.worlds[self.wid].lock().unwrap().get(tx, ty, tz) == block(bid, meta) {
                        self.sign_edit = Some((tx, ty, tz));
                        self.send(Buf::packet(0x36).position(tx, ty - self.client_wy, tz).take());
                    }
                }
                None => {
                    self.resync_block(tx, ty, tz);
                    self.resync_block(x, y, z);
                }
            }
            return Ok(());
        }
        // куда и каким боком — как решает код игры (placing.rs): клиент свой блок уже нарисовал
        let Some((id, _, dmg, _)) = item.filter(|it| placing::places(it.0, it.2)) else {
            // не блок — но огнивом клиент мог «поджечь»
            self.resync_block(tx, ty, tz);
            self.resync_block(x, y, z);
            return Ok(());
        };
        let plan = {
            let mut feet = vec![self.cur_pos()];
            feet.extend(self.sh.players.lock().unwrap().iter().filter(|(i, p)| **i != self.eid && p.wid == self.wid && p.gamemode != 3).map(|(_, p)| (p.x, p.y, p.z)));
            let w = self.sh.worlds[self.wid].lock().unwrap();
            let get = |a: i32, b: i32, c: i32| w.get(a, b, c);
            placing::Click { item: id, dmg, at: (x, y, z), face, hy, yaw, feet: &feet, get: &get }.plan()
        };
        let plan = plan.filter(|c| self.gamemode < 2 && c.iter().all(|(p, _)| (MIN_Y..=MAX_Y).contains(&p.1)));
        // только одинарные сундуки: клиент 1.8.9 нарисовал бы двойной, которого сервер не знает
        let pair = plan.as_ref().is_some_and(|c| {
            let ((a, b, d), st) = c[0];
            let w = self.sh.worlds[self.wid].lock().unwrap();
            st >> 4 == chest::BLOCK && chest::has_neighbour(|i, j, k| w.get(i, j, k), a, b, d)
        });
        if pair {
            self.msg("§cСундуки рядом ставить нельзя: двойных сундуков нет");
        }
        let Some(cells) = plan.filter(|_| !pair) else {
            // клиент мог нарисовать и рядом, и в самой клетке, и вторую половину
            for (a, b, c) in [(x, y, z), (tx, ty, tz), (tx, ty + 1, tz), (x, y + 1, z)] {
                self.resync_block(a, b, c);
            }
            return Ok(());
        };
        let ((ax, ay, az), first) = cells[0];
        self.place_counted(ax, ay, az, first);
        let stands = self.sh.worlds[self.wid].lock().unwrap().get(ax, ay, az) == first;
        for &((a, b, c), st) in &cells[1..] {
            if stands {
                self.set_block(a, b, c, st);
            } else {
                self.resync_block(a, b, c);
            }
        }
        if stands && chest::is_container(first >> 4) {
            // старая запись на этом месте (блок убрали мимо хука) — содержимое наружу, лут не раскрываем
            let k = (self.wid, ax, ay, az);
            let pre = chest::prefetch(&self.sh.chests, k);
            let old = self.sh.chests.lock().unwrap().forget_with(k, &|_| pre.clone());
            self.spawn_block_drops(ax, ay, az, old);
        }
        // свой блок рядом клиент мог и не угадать (двойной из половинок, верх растения) — сказать, что на месте клика
        if (ax, ay, az) != (tx, ty, tz) {
            self.resync_block(tx, ty, tz);
        }
        Ok(())
    }

    /// Меню выбора режима (modes.rs): видимые игроку режимы, онлайн и кредиты — клиенту MC189|Modes.
    fn modes_open(&mut self) {
        let cfg = modes::get();
        let (credits, total, worlds) = {
            let ps = self.sh.players.lock().unwrap();
            let mut w = std::collections::HashMap::<usize, usize>::new();
            for p in ps.values() {
                *w.entry(p.wid).or_default() += 1;
            }
            (ps.get(&self.eid).map(|p| p.credits), ps.len(), w)
        };
        let body = {
            let perms = self.sh.perms.lock().unwrap();
            modes::payload(&cfg, |p| perms.has(&self.name, p), credits, total, |w| worlds.get(&w).copied().unwrap_or(0))
        };
        self.modes_open = Some(std::time::Instant::now());
        self.send(Buf::packet(0x3F).string("MC189|Modes").bytes(&body).take());
    }

    /// Клик в меню режимов: только после modes_open; закрытый режим и режим без права — ничего.
    fn modes_click(&mut self, id: &str) {
        if !self.modes_open.take().is_some_and(|t| t.elapsed() < Duration::from_secs(120)) {
            return;
        }
        let cfg = modes::get();
        let res = {
            let perms = self.sh.perms.lock().unwrap();
            modes::action(&cfg, id, &self.name, |p| perms.has(&self.name, p))
        };
        match res {
            Ok(Some((false, line))) => self.command(&line),
            Ok(Some((true, line))) => {
                let sh = self.sh.clone();
                println!("[modes] {} → консоль: {line}", self.name);
                tokio::task::spawn_blocking(move || console(&sh, &line)); // как строки консоли из stdin
            }
            Ok(None) => {}
            Err(e) => println!("[modes] {}: {e}", self.name),
        }
    }

    /// Установка из руки: если блок встал — счётчик (в выживании по нему списывается предмет).
    fn place_counted(&self, x: i32, y: i32, z: i32, b: BlockState) {
        self.set_block(x, y, z, b);
        if self.sh.worlds[self.wid].lock().unwrap().get(x, y, z) == b {
            self.placed.set(self.placed.get() + 1);
        }
    }

    fn set_block(&self, x: i32, y: i32, z: i32, b: BlockState) {
        if self.sh.worlds[self.wid].lock().unwrap().protected(x, y, z) {
            self.resync_block(x, y, z);
            self.msg(if self.wid == SPACE { "§cСтену на краю карты сломать нельзя" } else { "§cБедрок на дне мира сломать нельзя" });
            return;
        }
        if self.wid == EARTH && in_bench(x, z) {
            self.resync_block(x, y, z);
            self.msg("§cВ зоне замеров строить нельзя");
            return;
        }
        // модули могут запретить
        let (old, fresh) = {
            let w = self.sh.worlds[self.wid].lock().unwrap();
            (w.get(x, y, z), !w.is_modified(x >> 4, y >> 4, z >> 4))
        };
        let cancel = if b == AIR { modules::block_break(self.eid, self.wid, x, y, z, old) } else { modules::block_place(self.eid, self.wid, x, y, z, b) };
        if cancel {
            self.resync_block(x, y, z);
            return;
        }
        if apply_block(&self.sh, self.wid, x, y, z, b, Some(self.eid)).is_some() {
            if b == AIR && matches!(old >> 4, 61 | 62) {
                self.furnace_broken(x, y, z);
            }
            // защита от фарма навыков: поставленное игроком запоминаем, сломанное — забываем (переключение двери — не в счёт)
            let mut pl = self.sh.placed.lock().unwrap();
            if b == AIR {
                pl.forget(self.wid, x, y, z);
            } else if b >> 4 != old >> 4 {
                pl.mark(self.wid, x, y, z);
            }
            drop(pl);
            if fresh && self.wid == SPACE {
                self.rocks_stale.set(true);
            }
        }
    }

    fn resync_block(&self, x: i32, y: i32, z: i32) {
        // блок — в моём ближайшем образе (позиции от клиента уже в нём; от хранилищ могут быть каноническими)
        let f = self.view(x as f64 + 0.5, z as f64 + 0.5);
        let (b, hidden) = {
            let w = self.sh.worlds[self.wid].lock().unwrap();
            (w.get(x, y, z), self.tall && w.enclosed(x >> 4, y >> 4, z >> 4))
        };
        let c = f.chunk(x >> 4, z >> 4);
        // куб целиком — только когда одиночный нельзя (как в apply_block_ex): в нём нет блоков, которые клиент поставил следом
        if self.tall && (hidden || !placing::client_knows(b) || self.stream.recent.fresh(c)) {
            let cube = self.sh.worlds[self.wid].lock().unwrap().cube(x >> 4, y >> 4, z >> 4, &mut None);
            let cubes = vec![(y >> 4, cube.unwrap_or_else(|| vec![AIR; 4096]))];
            if let Some(m) = cubes_msg(c.0, c.1, self.wy >> 4, self.ch >> 4, &cubes) {
                self.stream.recent.mark(c);
                self.send(m);
            }
            return;
        }
        let (bx, cy, bz) = f.block(x, y, z);
        if (0..self.ch).contains(&cy) {
            self.send(block_change(bx, cy, bz, b));
        }
    }

    fn set_gamemode(&mut self, gm: u8) {
        self.gamemode = gm;
        self.send(Buf::packet(0x2B).u8(3).f32(gm as f32).take());
        self.send(self.abilities());
        let pkt = {
            let mut ps = self.sh.players.lock().unwrap();
            let Some(p) = ps.get_mut(&self.eid) else { return };
            p.gamemode = gm;
            player_list_gamemode(p)
        };
        self.sh.broadcast(pkt, None);
    }

    fn can(&self, perm: &str) -> bool {
        self.sh.perms.lock().unwrap().has(&self.name, perm)
    }

    fn command(&mut self, line: &str) {
        let args: Vec<&str> = line.split_whitespace().collect();
        let first = args.first().copied().unwrap_or("");
        if !self.may(mc189_module_api::guard::COMMAND, self.cur_pos(), 0, line) {
            return;
        }
        // «//set …» → команда редактора "set"
        if let Some(ed) = first.strip_prefix('/') {
            let perm = if ed == "schem" || ed == "schematic" { "edit.schem" } else { "edit" };
            if !self.can(perm) {
                return self.msg("§cНет прав (нужно: edit). Права выдаёт оператор: /group, /op");
            }
            if !self.edit_command(ed, &args[1..]) {
                self.msg("§cНет такой команды редактора. //help");
            }
            return;
        }
        // sao: команды космоса выключены (docs/SAO-MODE.md §4) — до проверки прав
        if mode::sao() && sao_off_command(first) {
            return self.msg(SAO_OFF_MSG);
        }
        let need = match first {
            "space" => Some("world"),
            "earth" => Some("earth"),
            "build" => Some("build"),
            "setspawn" => Some("setspawn"),
            "gm" | "gamemode" => Some("gamemode"),
            "y" | "bench" | "tp" => Some("tp"),
            "save" => Some("save"),
            "ship" => ships::ship_perm(&args[1..]),
            "point" => Some("navpoint"),
            "op" | "deop" | "ops" => Some("op"),
            "group" | "perm" => Some("group"),
            "item" | "items" => items::item_perm(&args[1..]),
            "hand" | "рука" => Some("item.admin"),
            "ruin" | "ruins" => ruins::ruin_perm(&args[1..]),
            "tower" | "towers" => towers::tower_perm(&args[1..]),
            "planet" => Some("planet.admin"),
            "rock" => Some("ship"),
            "modes" | "menu" if args.get(1) == Some(&"reload") => Some("modes.admin"),
            c if admin::perm(c).is_some() => admin::perm(c),
            _ => None,
        };
        if let Some(p) = need {
            if !self.can(p) {
                return self.msg(&format!("§cНет прав (нужно: {p})"));
            }
        } else if self.sh.perms.lock().unwrap().denied(&self.name, &format!("command.{}", first.to_lowercase())) {
            return self.msg("§cЭта команда тебе недоступна"); // модуль ролей запретил то, что обычно можно всем
        }
        if matches!(first, "y" | "bench" | "tp" | "spawn") {
            self.ship_drop();
        }
        match first {
            "ship" => self.ship_command(&args[1..]),
            "nav" => self.nav_command(&args[1..]),
            "hangar" => self.ui_open("hangar"),
            "skills" => self.skills_command(&args[1..]),
            "builder" => self.builder_open(),
            "item" | "items" => self.item_command(&args[1..]),
            "hand" | "рука" => self.hand_open(),
            "ruin" | "ruins" => self.ruin_command(&args[1..]),
            "tower" | "towers" => self.tower_command(&args[1..]),
            "rock" => self.rock_command(&args[1..]),
            "point" => self.point_command(&args[1..]),
            "op" | "deop" => match args.get(1) {
                Some(n) => {
                    let on = first == "op";
                    self.sh.perms.lock().unwrap().op(n, on);
                    self.msg(&format!("§a{n}: {}", if on { "теперь оператор" } else { "больше не оператор" }));
                    self.sh.tell(n, if on { "§aТы теперь оператор" } else { "§eТы больше не оператор" });
                }
                None => self.msg("§c/op <ник>"),
            },
            "ops" => {
                let o = self.sh.perms.lock().unwrap().ops().join(", ");
                self.msg(&format!("§7Операторы: {o}"));
            }
            "group" | "perm" if self.sh.perms.lock().unwrap().roles().is_some() => {
                self.msg("§7Группы и права — в модуле ролей: §e/lp");
            }
            "group" | "perm" => {
                let out = self.sh.perms.lock().unwrap().command(&args[1..]);
                for l in out {
                    self.msg(&l);
                }
            }
            "help" => {
                let sao = mode::sao();
                let mut cmds = if sao { vec!["/spawn", "/hub", "/server <режим>", "/modes", "/list", "/skills [top <навык>]", "/item list|info"] } else { vec!["/spawn", "/list", "/hangar", "/ship call|store|info|list|utility", "/nav", "/skills [top <навык>]", "/item list|info"] };
                for (p, c) in [("world", "/space"), ("earth", "/earth"), ("build", "/build — мир построек"), ("setspawn", "/setspawn"), ("gamemode", "/gm <0-3> [ник]"), ("tp", "/tp <ник>|<кого> <к кому>, /tphere <ник>, /y <высота>, /bench"), ("time", "/day, /night, /time set|add"), ("weather", "/weather clear|rain"), ("heal", "/heal [ник]"), ("kill", "/kill [ник]"), ("clear", "/clear [ник] — очистить инвентарь"), ("kick", "/kick <ник> [причина]"), ("ban", "/ban <ник> [причина], /unban, /banlist"), ("say", "/say <текст>"), ("save", "/save"), ("ship", "/ship spawn|remove|tp, /rock near|tp"), ("ship.admin", "/ship hurt|fit|give|list all"), ("navpoint", "/point add|remove|move|info|color|list"), ("item.admin", "/item give|reload"), ("ruins.admin", "/ruin near|tp|reset"), ("towers.admin", "/tower list|near|tp|hp|clear|reset"), ("planet.admin", "/planet list|tp <имя>"), ("skills.admin", "/skills <ник>|set|addxp|reset"),
                    ("op", "/op, /deop, /ops"), ("group", "/group"), ("edit", "//help — редактор мира")] {
                    // sao: без команд космоса (/space, /earth, /build, /bench, корабли, руины, башни, планеты)
                    let c = if sao && p == "tp" { "/tp <ник>|<кого> <к кому>, /tphere <ник>, /y <высота>" } else if sao && p == "ship" { continue } else { c };
                    if sao && matches!(p, "world" | "earth" | "build" | "ship.admin" | "ruins.admin" | "towers.admin" | "planet.admin") {
                        continue;
                    }
                    if self.can(p) {
                        cmds.push(c);
                    }
                }
                self.msg(&format!("§7{}", cmds.join(", ")));
                for (c, h) in modules::help() {
                    self.msg(&format!("§7/{c} — {h}"));
                }
            }
            "planet" => self.planet_command(&args[1..]),
            "space" => self.switch_world(SPACE),
            "earth" => self.switch_world(EARTH),
            "build" => self.build_command(),
            "y" => match args.get(1).and_then(|s| s.parse::<i32>().ok()) {
                Some(h) if (MIN_Y..=MAX_Y).contains(&h) => {
                    let (x, _, z) = self.cur_pos();
                    if self.gamemode != 1 && self.gamemode != 3 {
                        self.set_gamemode(1);
                    }
                    self.send(Buf::packet(0x39).i8(0x01 | 0x02 | 0x04 | 0x08).f32(0.05).f32(0.1).take());
                    self.teleport_world(x, h as f64, z, 0.0, 0.0);
                }
                _ => self.msg(&format!("§c/y <высота от {MIN_Y} до {MAX_Y}>")),
            },
            "bench" => {
                if self.wid != EARTH {
                    self.switch_world(EARTH);
                }
                let (x, y, z, yaw, pitch) = BENCH_POS;
                self.set_gamemode(1);
                // креатив + сразу в полёте, чтобы висеть в точке замера
                self.send(Buf::packet(0x39).i8(0x01 | 0x02 | 0x04 | 0x08).f32(0.05).f32(0.1).take());
                self.teleport_world(x, y, z, yaw, pitch);
                self.msg("§bТочка замера. Дождись прогрузки (5–10 с), не трогай мышь и клавиши.");
                self.msg("§bF6 — замер 30 с, F7 — показать/скрыть счётчик. Отчёт: папка игры → bench.");
            }
            "gm" | "gamemode" if args.len() >= 3 => {
                self.admin_command("gm", &args[1..]);
            }
            "gm" | "gamemode" => match args.get(1).and_then(|s| s.parse::<u8>().ok()) {
                Some(g @ 0..=3) => {
                    self.set_gamemode(g);
                    self.msg(&format!("§aРежим игры: {g}"));
                }
                _ => self.msg("§c/gm <0|1|2|3>"),
            },
            // модуль может не пустить (раунд «Хамелеона»)
            "spawn" => {
                let h = hub();
                if !modules::command(self.eid, "spawn", "") && self.may_go(mc189_module_api::guard::TELEPORT, h.0, (h.1, h.2, h.3), "spawn") {
                    self.go_hub();
                }
            }
            // переход между режимами через прокси (docs/BRIDGE.md)
            "hub" | "lobby" | "l" => {
                if bridge::is_hub() {
                    self.ship_drop();
                    self.go_hub();
                } else {
                    self.transfer(&bridge::hub_id());
                }
            }
            "server" => match args.get(1).map(|s| s.to_lowercase()) {
                Some(id) if bridge::valid_id(&id) && !bridge::known(&id) => self.msg(&format!("§cНет режима «{id}»")),
                Some(id) if bridge::valid_id(&id) => {
                    if bridge::server_id().as_deref() == Some(id.as_str()) || (id == "hub" && bridge::is_hub()) {
                        self.msg("§7Ты уже здесь");
                    } else {
                        self.transfer(&id);
                    }
                }
                _ => self.msg("§c/server <режим> §7(например /server cham), /hub — главный сервер"),
            },
            // режим на настоящей 1.21.11 (docs/DUAL.md): из меню — "command": "dual paper"
            "dual" => self.dual(args.get(1).copied().unwrap_or("")),
            "modes" | "menu" if args.get(1) == Some(&"reload") => match modes::reload() {
                Ok(n) => self.msg(&format!("§aМеню режимов перечитано: режимов {n}")),
                Err(e) => self.msg(&format!("§cmodes.json не принят: {e} (осталось прежнее меню)")),
            },
            // своё меню из студии (модуль canvas, меню «modes», docs/GPT-MENU.md) — если есть и клиент умеет; иначе встроенное
            "modes" | "menu" => {
                if !modules::plugin_message(self.eid, "MC189|ModesOpen", &[]) {
                    self.modes_open();
                }
            }
            "setspawn" => {
                if self.wid == BUILD {
                    return self.msg("§cСтанцию-хаб нельзя ставить в мире построек");
                }
                let (x, y, z) = self.cur_pos();
                let yaw = self.sh.players.lock().unwrap().get(&self.eid).map_or(0.0, |p| p.yaw);
                accounts::set_hub(self.wid, x, y, z, yaw);
                modules::command(self.eid, "setspawn", ""); // модуль режима — его лобби теперь тоже здесь
                self.msg(&format!("§aТочка появления (станция-хаб): {} {x:.1} {y:.1} {z:.1}", world_name(self.wid)));
            }
            "list" => {
                let names: Vec<String> = self.sh.players.lock().unwrap().values().map(|p| if p.style.tab.is_empty() { p.name.clone() } else { format!("{}§7", p.style.tab) }).collect();
                self.msg(&format!("§7Онлайн ({}): {}", names.len(), names.join(", ")));
            }
            "tp" if args.len() >= 3 && args[1].parse::<f64>().is_err() => {
                // /tp <кого> <к кому> | /tp <кого> <x> <y> <z> (admin.rs)
                self.admin_command("tp", &args[1..]);
            }
            "tp" => {
                let Some(target) = args.get(1) else { return self.msg("§c/tp <ник> | <x> <y> <z> | <точка навигации>") };
                // /tp x y z — в текущем мире
                if let [Some(x), Some(y), Some(z)] = [1, 2, 3].map(|i| args.get(i).and_then(|s| s.parse::<f64>().ok()).filter(|v| v.is_finite())) {
                    if !(MIN_Y as f64..=MAX_Y as f64).contains(&y) {
                        return self.msg(&format!("§cВысота от {MIN_Y} до {MAX_Y}"));
                    }
                    if !self.may_go(mc189_module_api::guard::TELEPORT, self.wid, (x, y, z), "tp") {
                        return;
                    }
                    let (yaw, pitch) = self.look();
                    return self.teleport_world(x, y, z, yaw, pitch);
                }
                // /tp <точка навигации> — к ней; к планете — на поверхность верхней грани (место посадки)
                // sao: только точки мира 0 (в чужом navpoints.json могли остаться космические)
                let np = navpoints::points().lock().unwrap().get(target).cloned().filter(|p| !mode::sao() || p.world == EARTH);
                if let Some(p) = np.filter(|_| !self.sh.players.lock().unwrap().values().any(|p| p.name.eq_ignore_ascii_case(target))) {
                    // планета: блочной поверхности в космосе больше нет — на поверхность её мира (место посадки)
                    let rank = (p.kind == 1 && p.world == SPACE)
                        .then(|| space::planets().position(|b| (b.x as f64 - p.pos[0]).abs() < 1.0 && (b.y as f64 - p.pos[1]).abs() < 1.0 && (b.z as f64 - p.pos[2]).abs() < 1.0))
                        .flatten();
                    let (world, (x, y, z)) = match rank {
                        Some(r) => (planet_world::planet_wid(r), planet_world::get(r).landing()),
                        None => (p.world, (p.pos[0], p.pos[1], p.pos[2])),
                    };
                    if !self.may_go(mc189_module_api::guard::TELEPORT, world, (x, y, z), "tp") {
                        return;
                    }
                    self.msg(&format!("§aТелепорт: {} ({x:.0} {y:.0} {z:.0})", p.title));
                    if world != self.wid {
                        // другой мир — сразу в точку (столбцы один раз)
                        self.go_world(world, (x, y, z, 0.0, 0.0));
                        return;
                    }
                    let (x, z) = self.near_me(x, z); // замкнутый мир: к ближайшему образу точки
                    return self.teleport_world(x, y, z, 0.0, 0.0);
                }
                let pos = self
                    .sh
                    .players
                    .lock()
                    .unwrap()
                    .values()
                    .find(|p| p.name.eq_ignore_ascii_case(target))
                    .map(|p| (p.x, p.y, p.z, p.wid));
                match pos {
                    Some(p) if !self.may_go(mc189_module_api::guard::TELEPORT, p.3, (p.0, p.1, p.2), "tp") => {}
                    Some(p) => {
                        if p.3 != self.wid {
                            // другой мир — сразу к игроку (столбцы один раз, не у точки появления мира)
                            self.go_world(p.3, (p.0, p.1, p.2, 0.0, 0.0));
                            return;
                        }
                        let (x, z) = self.near_me(p.0, p.2); // замкнутый мир: к ближайшему образу игрока
                        let (yaw, pitch) = self.look();
                        self.teleport_world(x, p.1, z, yaw, pitch)
                    }
                    None => self.msg("§cНет такого игрока"),
                }
            }
            "save" => {
                let c: usize = self.sh.worlds.iter().map(|w| w.lock().unwrap().save()).sum();
                self.msg(&format!("§aСохранено кубов: {c}"));
            }
            name if admin::perm(name).is_some() && self.admin_command(name, &args[1..]) => {}
            name => {
                let rest = line.trim_start().strip_prefix(name).unwrap_or("").trim();
                if !modules::command(self.eid, name, rest) {
                    self.msg("§cНеизвестная команда. /help");
                }
            }
        }
    }

    fn on_packet(&mut self, id: i32, r: &mut Reader) -> Result<()> {
        let ho_enabled = self.sh.players.lock().unwrap().get(&self.eid).is_some_and(|p| p.hobuild);
        if ho_enabled && (self.gamemode != 1 || !self.can("hobuild")) {
            if let Some(p) = self.sh.players.lock().unwrap().get_mut(&self.eid) { p.hobuild = false; }
            self.send(Buf::packet(0x3F).string("MC189|HoBuild").u8(0).take());
            modules::plugin_message(self.eid, "MC189|HoReset", &[]);
        }
        self.zone_tick(); // дозы излучения башни ИИ (towers.rs) — и мёртвому: счётчик не копится
        // мёртвый (экран смерти): только чат, настройки, свои сообщения и «Возродиться»
        if self.dead && !matches!(id, 0x00 | 0x01 | 0x0F | 0x15 | 0x16 | 0x17) {
            return Ok(());
        }
        let res = self.on_packet_inner(id, r);
        self.regen();
        res
    }

    fn on_packet_inner(&mut self, id: i32, r: &mut Reader) -> Result<()> {
        match id {
            0x00 => {} // keep-alive ответ
            0x01 => {
                let text = r.string(100)?;
                if let Some(cmd) = text.strip_prefix('/') {
                    self.command(cmd);
                } else {
                    let name = self.sh.players.lock().unwrap().get(&self.eid).map(|p| p.name.clone()).unwrap_or_default();
                    // '§' — цвета, "${" — защита старых клиентов от Log4Shell
                    let mut clean: String = text.chars().filter(|c| *c != '§').collect::<String>().replace("${", "$ {");
                    let (mute, paint, line) = {
                        let p = self.sh.perms.lock().unwrap();
                        (p.denied(&name, "chat.write"), p.roles().is_some() && p.has(&name, "chat.color"), p.style(&name).chat)
                    };
                    if mute {
                        self.msg("§cТебе нельзя писать в чат");
                    } else if !modules::chat(self.eid, &clean) {
                        if paint {
                            clean = paint_chat(&clean);
                        }
                        self.sh.player_chat(self.eid, &if line.is_empty() { format!("<{name}> {clean}") } else { line.replace("{msg}", &clean) });
                    }
                }
            }
            0x03 => {
                let og = r.bool().unwrap_or(true);
                let y = self.cur_pos().1;
                self.fall(y, og);
                self.pickup(); // стоит на месте
            }
            0x04 => {
                let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                let og = r.bool().unwrap_or(true);
                if self.stale_move(x, y, z, false) {
                    return Ok(());
                }
                let cy = self.client_y(y, false);
                let wy = cy.unwrap_or(self.cur_pos().1);
                if !self.step(x, wy, z) {
                    return Ok(());
                }
                self.moved(Some((x, wy, z)), None);
                if cy.is_some() {
                    self.fall(wy, og);
                }
                self.pickup();
            }
            0x05 => {
                let (yaw, pitch) = (r.f32()?, r.f32()?);
                self.moved(None, Some((yaw, pitch)));
            }
            0x06 => {
                let (x, y, z) = (r.f64()?, r.f64()?, r.f64()?);
                let (yaw, pitch) = (r.f32()?, r.f32()?);
                let og = r.bool().unwrap_or(true);
                if self.stale_move(x, y, z, true) {
                    return Ok(());
                }
                let cy = self.client_y(y, true);
                let wy = cy.unwrap_or(self.cur_pos().1);
                if !self.step(x, wy, z) {
                    return Ok(());
                }
                self.moved(Some((x, wy, z)), Some((yaw, pitch)));
                if cy.is_some() {
                    self.fall(wy, og);
                }
                self.pickup();
            }
            0x07 => {
                let status = r.i8()?;
                let (x, y, z) = r.position()?;
                let face = r.i8().unwrap_or(1);
                let y = y + self.client_wy;
                // в корабле ЛКМ — бур (MC189|ShipC DRILL), не копание: статусы копания отбрасываются
                if self.ship.is_some() && matches!(status, 0 | 1 | 2) {
                    self.resync_block(x, y, z);
                    return Ok(());
                }
                if matches!(status, 0 | 2) && self.hobuild_active() && !self.block_in_reach(x, y, z) {
                    self.resync_block(x, y, z);
                    return Ok(());
                }
                // топорик редактора: ЛКМ — точка 1, блок не ломаем
                if status == 3 || status == 4 {
                    if self.gamemode != 3 {
                        // модуль может забрать Q себе (оружие: перезарядка) — тогда предмет остаётся в руке
                        let slot = inventory::HOTBAR + self.held;
                        if let Some(it) = self.inv.held(self.held) {
                            if modules::use_item(self.eid, mc189_module_api::use_kind::DROP, slot, it) {
                                self.inv_changed();
                                return Ok(());
                            }
                        }
                        self.drop_held(status == 3);
                    }
                    return Ok(());
                }
                if status == 0 && self.inv.held(self.held).is_some_and(|i| i.0 == edit::WAND) && self.can_select() {
                    self.wand_click(true, x, y, z);
                    self.resync_block(x, y, z);
                    return Ok(());
                }
                let creative = self.gamemode == 1;
                // выживание: ломать можно только начатый (статус 0) блок в пределах досягаемости; мгновенно
                // ломающиеся (трава, цветы, факелы) клиент присылает одним статусом 0
                let mut status = status;
                let mut dig_since: Option<std::time::Instant> = None;
                if !creative {
                    if status == 1 {
                        self.dig = None;
                    } else if status == 0 {
                        self.dig = Some(((x, y, z), std::time::Instant::now()));
                        let b = self.sh.worlds[self.wid].lock().unwrap().get(x, y, z);
                        if instant_break(b) {
                            status = 2;
                        }
                    }
                    if status == 2 {
                        let (px, py, pz) = self.cur_pos();
                        let (dx, dy, dz) = (x as f64 + 0.5 - px, y as f64 + 0.5 - (py + 1.62), z as f64 + 0.5 - pz);
                        let started = self.dig.is_some_and(|(p, t)| p == (x, y, z) && t.elapsed() < Duration::from_secs(60));
                        if !started || dx * dx + dy * dy + dz * dz > 6.5 * 6.5 {
                            self.resync_block(x, y, z);
                            return Ok(());
                        }
                        dig_since = self.dig.map(|d| d.1);
                        self.dig = None;
                    }
                }
                // башня ИИ (towers.rs): ядро — удары, узел — инструмент по классу, тайник — замок 5 мин
                if ((status == 0 && creative) || (status == 2 && !creative)) && self.tower_dig(x, y, z, creative, dig_since) {
                    return Ok(());
                }
                if (status == 0 && creative) || (status == 2 && !creative) {
                    if self.gamemode == 2 || self.gamemode == 3 || (!creative && y == MIN_Y) {
                        self.resync_block(x, y, z);
                    } else {
                        // дверь и двухэтажное растение ломаются целиком: и нижняя, и верхняя половинка
                        let old = self.sh.worlds[self.wid].lock().unwrap().get(x, y, z);
                        let other = placing::other_half(old).map(|d| (x + d.0, y + d.1, z + d.2));
                        let placed = self.sh.placed.lock().unwrap().is_placed(self.wid, x, y, z);
                        self.set_block(x, y, z, AIR);
                        if self.survival() && old != AIR && self.sh.worlds[self.wid].lock().unwrap().get(x, y, z) == AIR {
                            self.mined(x, y, z, old, placed); // добыча, опыт навыков, двойная добыча (mining.rs)
                            if !instant_break(old) {
                                self.tool_after_break(x, y, z, old, face); // прочность, кирка-молот 3×3
                            }
                        }
                        if let Some((ox, oy, oz)) = other {
                            let w = self.sh.worlds[self.wid].lock().unwrap().get(ox, oy, oz);
                            if w >> 4 == old >> 4 && (w & 8) != (old & 8) {
                                self.set_block(ox, oy, oz, AIR);
                            }
                        }
                    }
                }
            }
            0x08 => {
                let (x, y, z) = r.position()?;
                let y = y + self.client_wy;
                let face = r.u8()?;
                let sent = r.slot()?;
                if face != 255 && self.hobuild_active() && !self.block_in_reach(x, y, z) {
                    self.resync_block(x, y, z);
                    return Ok(());
                }
                // в выживании ставим то, что на самом деле в руке по серверу (клиенту не верим)
                let item = if self.survival() { self.inv.held(self.held) } else { sent };
                // предмет модуля (оружие): ПКМ забирает модуль — блок не ставится
                if let Some(it) = item.filter(|_| self.gamemode != 3) {
                    if modules::use_item(self.eid, mc189_module_api::use_kind::RIGHT, inventory::HOTBAR + self.held, it) {
                        if face != 255 {
                            self.resync_block(x, y, z);
                        }
                        return Ok(());
                    }
                    // закреплённый предмет лобби — не блок и не еда, даже если модуль клик не взял
                    if locks::is(it) {
                        if face != 255 {
                            self.resync_block(x, y, z);
                        }
                        self.inv_changed();
                        return Ok(());
                    }
                }
                if face == 255 {
                    return Ok(());
                }
                // Пока основная рука пуста, размещаем блок из дополнительной.
                // Интерактивные блоки по-прежнему обрабатываются первыми внутри on_place.
                let use_offhand = self.offhand_client && item.is_none() && self.gamemode < 2
                    && self.inv.offhand.is_some_and(|i| placing::places(i.0, i.2));
                let item = if use_offhand { self.inv.offhand } else { item };
                let placed_before = self.placed.get();
                let res = self.on_place(r, x, y, z, face, item);
                if self.survival() && self.placed.get() > placed_before && item.is_some_and(|i| placing::places(i.0, i.2)) {
                    if use_offhand {
                        if let Some((id, n, damage, x)) = self.inv.offhand {
                            self.inv.offhand = if n > 1 { Some((id, n - 1, damage, x)) } else { None };
                            self.inv_changed();
                        }
                    } else {
                        self.consume_held();
                    }
                }
                return res;
            }
            0x09 => {
                let s = r.i16()?;
                if (0..9).contains(&s) {
                    self.held = s as usize;
                    self.mirror_inv(true);
                }
            }
            0x02 => {
                // клик по сущности: лобби (голограммы, НПС, витрины модулей) — модулю; прочее ядро не обрабатывает
                let target = r.varint()?;
                let kind = r.varint()?;
                if self.gamemode != 3 && self.may(mc189_module_api::guard::ENTITY, self.cur_pos(), target, "") {
                    lobby::click(&self.sh, self.eid, target, kind);
                }
            }
            0x0D => {
                let w = r.u8()?;
                self.on_close(w);
            }
            0x12 => {
                // текст таблички: только той, что игрок только что поставил (редактор открыл сервер)
                let (x, y, z) = r.position()?;
                let y = y + self.client_wy;
                let lines = [r.string(1024)?, r.string(1024)?, r.string(1024)?, r.string(1024)?];
                if self.sign_edit.take() == Some((x, y, z)) {
                    signs::set(&self.sh, (self.wid, x, y, z), lines);
                }
            }
            0x0E => {
                let (window, slot, button, action, mode) = (r.u8()?, r.i16()?, r.u8()?, r.i16()?, r.u8()?);
                let _ = r.slot();
                self.on_click(window, slot, button, action, mode);
            }
            0x0F => {} // подтверждение транзакции — сервер всегда принимает клики
            0x16 => {
                if r.varint()? == 0 {
                    self.respawn();
                }
            }
            0x0A => {
                self.sh.broadcast_world(self.wid, Buf::packet(0x0B).varint(self.eid).u8(0).take(), Some(self.eid));
            }
            0x0B => {
                let _eid = r.varint()?;
                let action = r.varint()?;
                if action == 0 || action == 1 {
                    let s = action == 0;
                    if let Some(p) = self.sh.players.lock().unwrap().get_mut(&self.eid) {
                        p.sneaking = s;
                    }
                    self.sh.broadcast_world(self.wid, sneak_meta(self.eid, s), Some(self.eid));
                }
            }
            0x10 => {
                let slot = r.i16()?;
                let item = r.slot()?;
                self.on_creative_slot(slot, item);
            }
            0x15 => {
                let _lang = r.string(16)?;
                let vd = (r.i8()? as i32).clamp(2, 32);
                // режим чата, цвета чата, части скина (у старых ботов могут отсутствовать)
                if r.remaining() >= 3 {
                    let _chat = r.i8()?;
                    let _colors = r.u8()?;
                    let parts = r.u8()? & 0x7F;
                    let changed = self.sh.players.lock().unwrap().get_mut(&self.eid).map_or(false, |p| {
                        let c = p.parts != parts;
                        p.parts = parts;
                        c
                    });
                    if changed {
                        self.sh.broadcast_world(self.wid, parts_meta(self.eid, parts), None);
                    }
                }
                if vd != self.vd {
                    self.vd = vd;
                    if let Some(p) = self.sh.players.lock().unwrap().get_mut(&self.eid) {
                        p.vd = vd;
                    }
                    self.center = (i32::MAX, 0);
                    let (x, y, z) = self.cur_pos();
                    self.update_view(x, z, false);
                    self.tall_extend(y - self.wy as f64);
                    println!("дальность клиента eid {}: {vd}", self.eid);
                }
            }
            0x17 => {
                let ch = r.string(20)?;
                match ch.as_str() {
                    "MC189|Hi" => {
                        let ver = if r.remaining() >= 4 { r.i32()? } else { 1 };
                        self.vrd = if r.remaining() >= 4 { r.i32()?.clamp(0, 32) } else { 0 };
                        self.seamless = true;
                        // версия 3 — клиент планет v3: MC189|Planet (ENV, START/READY/COMMIT/ARRIVED)
                        self.planet_client = ver >= 3;
                        if ver >= 2 {
                            self.enter_tall();
                        } else {
                            self.send(Buf::packet(0x3F).string("MC189|Win").i32(self.wy).take());
                            println!("клиент со сдвигом окна: eid {}", self.eid);
                        }
                    }
                    "MC189|Skin" => self.on_skin(r.rest()),
                    // ресурсы панелей (assets.rs, docs/HOLO.md §3): 1 GET sha смещение → кусок
                    // клиент умеет модули с сервера (clientmods.rs, docs/CLIENT-MODULES.md)
                    "MC189|ModsC" => self.send(clientmods::hello(self.eid)),
                    "MC189|AssetC" => {
                        let mut q = proto::Reader::new(r.rest());
                        if q.u8().ok() == Some(1) {
                            if let (Ok(sha), Ok(off)) = (q.string(64), q.i32()) {
                                if let Some(pkt) = assets::part(&sha, off.max(0) as u32) {
                                    self.send(pkt);
                                }
                            }
                        }
                    }
                    // модель НПС (lobby.rs, docs/LOBBY.md §7): 1 GET sha → оснастка
                    "MC189|ModelC" => {
                        let d = r.rest();
                        let mut q = proto::Reader::new(d);
                        if q.u8().ok() == Some(1) {
                            if let Some(pkt) = q.string(64).ok().and_then(|sha| lobby::model_get(self.eid, &sha)) {
                                self.send(pkt);
                            }
                        }
                    }
                    "MC189|HoReset" => {}, // внутреннее событие ядра, не запрос клиента
                    // sao: кораблей и планет нет — молча игнорируем
                    "MC189|ShipC" | "MC189|PlanetC" if mode::sao() => {}
                    "MC189|ShipC" => self.on_ship_packet(r.rest())?,
                    "MC189|PlanetC" => self.on_planet_packet(r.rest()),
                    // sao: окно ангара (клавиша H) — отказ; навыки (K) и прочие окна — как есть
                    "MC189|ModesC" => {
                        let id = String::from_utf8_lossy(r.rest()).trim().to_string();
                        // «cham:…» и прочее своё — модулям, остальное — меню режимов сервера
                        if !modules::plugin_message(self.eid, "MC189|ModesC", id.as_bytes()) {
                            self.modes_click(&id);
                        }
                    }
                    "MC189|UiC" => {
                        let d = r.rest();
                        if mode::sao() && ui_hangar(d) {
                            self.msg(SAO_OFF_MSG);
                        } else {
                            self.on_ui_packet(d)?;
                        }
                    }
                    "MC189|ItemsHave" => self.on_items_have(r.rest()),
                    editor::CH => self.ed_packet(r.rest())?,
                    "MC189|Caps" => {
                        let v: serde_json::Value = serde_json::from_slice(r.rest()).unwrap_or_default();
                        self.caps_dual = v["dual"].as_i64() == Some(1);
                    }
                    "MC189|HandC" => self.on_hand(r.rest()),
                    "MC189|OffHand" => {
                        // 0 — запрос состояния, 1 — обмен с активной ячейкой.
                        // Никакие данные о предметах от клиента не принимаются.
                        let data = r.rest();
                        if data == [1] && self.offhand_client && !self.dead && self.gamemode != 3
                            && self.table.is_none() && self.furnace.is_none() && self.repair.is_none() && self.chest.is_none()
                        {
                            if !self.survival() || !self.inv.held(self.held).is_some_and(locks::is) {
                                self.inv.swap_offhand(self.held);
                            }
                            self.inv_changed();
                        } else if data.len() == 3 && data[0] == 2 && data[1] <= 1 && data[2] <= 1
                            && self.offhand_client && !self.dead && self.survival()
                            && self.table.is_none() && self.furnace.is_none() && self.repair.is_none() && self.chest.is_none()
                        {
                            self.inv.click_offhand(data[1], data[2] == 1);
                            self.inv_changed();
                        } else if data.len() == 2 && data[0] == 3 && data[1] <= 8
                            && self.offhand_client && !self.dead && self.survival()
                            && self.table.is_none() && self.furnace.is_none() && self.repair.is_none() && self.chest.is_none()
                        {
                            if !self.inv.held(data[1] as usize).is_some_and(locks::is) {
                                self.inv.offhand_hotbar(data[1]);
                            }
                            self.inv_changed();
                        } else if data.len() == 2 && data[0] == 4 && data[1] <= 1
                            && self.offhand_client && !self.dead && self.survival()
                            && self.table.is_none() && self.furnace.is_none() && self.repair.is_none() && self.chest.is_none()
                        {
                            if let Some(item) = self.inv.offhand_drop(data[1] == 1) {
                                self.throw_items(vec![item]);
                            }
                            self.inv_changed();
                        } else if data == [0] {
                            self.offhand_client = true;
                            self.offhand_sync();
                        }
                    }
                    "MC189|Ack" => {
                        let w = r.i32()?;
                        if self.pending_y.is_none() {
                            self.client_wy = w;
                        }
                    }
                    // свои каналы модулей (например MC189|Gun)
                    other => {
                        modules::plugin_message(self.eid, other, r.rest());
                    }
                }
            }
            _ => {} // остальное пока игнорируем
        }
        Ok(())
    }
}

/// MC189|UiC про окно ангара: открыть (1), выбор (2) или кнопка (3) в окне "hangar".
fn ui_hangar(d: &[u8]) -> bool {
    let mut r = Reader::new(d);
    matches!(r.u8(), Ok(1..=3)) && r.string(32).is_ok_and(|w| w == "hangar")
}

/// «&a» → цвет в сообщении того, кому можно (право chat.color).
fn paint_chat(s: &str) -> String {
    let c: Vec<char> = s.chars().collect();
    (0..c.len()).map(|i| if c[i] == '&' && c.get(i + 1).is_some_and(|n| "0123456789abcdefklmnorABCDEFKLMNOR".contains(*n)) { '§' } else { c[i] }).collect()
}

/// Проверка MC189|Skin: поля на месте, картинки — PNG.
/// Команда для скрытых ников (модули, ABI 5).
const NAMETAG_TEAM: &str = "mc189hide";

fn nametag_team_create(names: &[String]) -> Vec<u8> {
    let mut b = Buf::packet(0x3E);
    b.string(NAMETAG_TEAM).u8(0).string("").string("").string("").u8(0).string("never").u8(15).varint(names.len() as i32);
    for n in names {
        b.string(n);
    }
    b.take()
}

/// Временный скин игрока от модуля: data — MC189|Skin без ника; пусто — вернуть свой (или обычный, если своего нет).
fn skin_override(sh: &Shared, p: i32, data: &[u8]) -> bool {
    if !data.is_empty() && !skin_ok(data) {
        return false;
    }
    let body = {
        let mut ps = sh.players.lock().unwrap();
        let Some(pl) = ps.get_mut(&p) else { return false };
        if data.is_empty() {
            if pl.skin_override.take().is_none() {
                return true;
            }
            // своего нет — «пустой» скин: у клиентов снова обычный
            pl.skin.clone().unwrap_or_else(|| Buf::packet(0x3F).string("MC189|Skin").string(&pl.name).u8(0).u16(0).u16(0).take())
        } else {
            let b = Buf::packet(0x3F).string("MC189|Skin").string(&pl.name).bytes(data).take();
            pl.skin_override = Some(b.clone());
            b
        }
    };
    sh.broadcast(body, None);
    true
}

/// Выгружен модуль: вернуть всем свои скины и ники (временные ставят только модули).
pub fn clear_overrides(sh: &Shared) {
    for p in sh.players.lock().unwrap().values_mut() {
        p.hitbox.clear();
        p.immortal = false;
    }
    let ids: Vec<i32> = sh.players.lock().unwrap().iter().filter(|(_, p)| p.skin_override.is_some() || p.nametag_hidden).map(|(id, _)| *id).collect();
    for id in ids {
        skin_override(sh, id, &[]);
        nametag(sh, id, true);
    }
}

/// Ник над головой виден (true) или скрыт у всех (false).
fn nametag(sh: &Shared, p: i32, visible: bool) -> bool {
    let name = {
        let mut ps = sh.players.lock().unwrap();
        let Some(pl) = ps.get_mut(&p) else { return false };
        if pl.nametag_hidden == !visible {
            return true;
        }
        pl.nametag_hidden = !visible;
        pl.name.clone()
    };
    // 3 — добавить в команду (скрыть), 4 — убрать
    sh.broadcast(Buf::packet(0x3E).string(NAMETAG_TEAM).u8(if visible { 4 } else { 3 }).varint(1).string(&name).take(), None);
    if visible {
        // снова с приставкой роли: из её команды игрока забрала команда скрытых
        let style = sh.players.lock().unwrap().get(&p).map(|p| p.style.clone()).unwrap_or_default();
        role_show(&name, false, &style).into_iter().for_each(|b| sh.broadcast(b, None));
    }
    true
}

fn skin_ok(d: &[u8]) -> bool {
    const PNG: &[u8] = &[0x89, 0x50, 0x4E, 0x47];
    let mut r = Reader::new(d);
    let ok = (|| -> Result<bool> {
        let model = r.u8()?;
        let n = r.u16()? as usize;
        let skin = r.bytes(n)?;
        let n = r.u16()? as usize;
        let cape = r.bytes(n)?;
        Ok(model <= 1 && (skin.is_empty() || skin.starts_with(PNG)) && (cape.is_empty() || cape.starts_with(PNG)) && r.remaining() == 0)
    })();
    d.len() <= 32000 && ok.unwrap_or(false)
}

/// MC189|Bodies: солнце и планеты для вида издалека — n (u16), затем
/// вид u8, x/y/z/радиус i32, цвет A, цвет B (RGB i32), полосы u8.
fn bodies_msg() -> Vec<u8> {
    let bs = space::bodies();
    let mut p = Buf::packet(0x3F);
    p.string("MC189|Bodies").u16(bs.len() as u16);
    for b in bs {
        p.u8(b.kind).i32(b.x).i32(b.y).i32(b.z).i32(b.r).i32(b.rgb_a as i32).i32(b.rgb_b as i32).u8(b.banded as u8);
    }
    p.take()
}

/// Двойники глыб: в каком радиусе и через сколько блоков полёта обновлять список.
const ROCKS_RADIUS: f64 = 1500.0;
const ROCKS_RESEND: f64 = 400.0;

/// MC189|Rocks: астероиды и метеориты вокруг (клиент рисует их за дальностью прорисовки) — центр x/y/z f64, n (u16),
/// затем x/y/z/радиус f32, seed i64, метеорит u8. Форма глыбы у клиента — по той же формуле, что у генератора.
/// Глыбы, которые игроки уже меняли, не шлём: их двойник проступил бы в раскопе.
fn rocks_msg(w: &world::World, x: f64, y: f64, z: f64) -> Vec<u8> {
    let rs: Vec<_> = space::rocks_near(x, y, z, ROCKS_RADIUS, 4000)
        .into_iter()
        .filter(|r| {
            let e = r.3 as f64 * 1.25 + 1.0;
            let c = |v: f32, d: f64| ((v as f64 + d).floor() as i32) >> 4;
            for cx in c(r.0, -e)..=c(r.0, e) {
                for cy in c(r.1, -e)..=c(r.1, e) {
                    for cz in c(r.2, -e)..=c(r.2, e) {
                        if w.is_modified(cx, cy, cz) {
                            return false;
                        }
                    }
                }
            }
            true
        })
        .collect();
    let mut p = Buf::packet(0x3F);
    p.string("MC189|Rocks").f64(x).f64(y).f64(z).u16(rs.len() as u16);
    for (rx, ry, rz, r, seed, meteor) in rs {
        p.i32(rx.to_bits() as i32).i32(ry.to_bits() as i32).i32(rz.to_bits() as i32).i32(r.to_bits() as i32).i64(seed as i64).u8(meteor as u8);
    }
    p.take()
}

/// Сообщения высокого клиента: канал, cx, cz, n, n × (номер секции клиента u8, 4096 × u16 LE).
fn tall_entry_msg(ch: &str, cx: i32, cz: i32, entries: &[(u8, &[u16])]) -> Vec<u8> {
    let mut p = Buf::packet(0x3F);
    p.string(ch).i32(cx).i32(cz).u8(entries.len() as u8);
    for (i, c) in entries {
        p.u8(*i);
        for b in c.iter() {
            p.bytes(&b.to_le_bytes());
        }
    }
    p.take()
}

/// Кубы по столбцам: столбец и его (мировой номер по высоте, блоки).
type Cubes = Vec<((i32, i32), Vec<(i32, Vec<u16>)>)>;

/// Изменённый куб — и отдельно соседние сплошные (near: их могли не прислать как закрытые), по столбцам.
fn changed_cubes(w: &World, cx: i32, cy: i32, cz: i32, near: bool) -> (Cubes, Cubes) {
    let get = |x: i32, y: i32, z: i32| w.cube(x, y, z, &mut None).unwrap_or_else(|| vec![AIR; 4096]);
    let own = vec![((cx, cz), vec![(cy, get(cx, cy, cz))])];
    let mut out: Cubes = Vec::new();
    if !near {
        return (own, out);
    }
    let mut add = |x: i32, y: i32, z: i32| {
        if !w.is_full(x, y, z) {
            return;
        }
        let c = get(x, y, z);
        match out.iter_mut().find(|(k, _)| *k == (x, z)) {
            Some((_, v)) => v.push((y, c)),
            None => out.push(((x, z), vec![(y, c)])),
        }
    };
    for (dx, dy, dz) in [(0, 1, 0), (0, -1, 0), (1, 0, 0), (-1, 0, 0), (0, 0, 1), (0, 0, -1)] {
        add(cx + dx, cy + dy, cz + dz);
    }
    (own, out)
}

/// MC189|Sec с заданными кубами (мировой номер куба по высоте) в окне получателя.
fn cubes_msg(cx: i32, cz: i32, base: i32, sections: i32, cubes: &[(i32, Vec<u16>)]) -> Option<Vec<u8>> {
    let entries: Vec<(u8, &[u16])> = cubes
        .iter()
        .filter(|(y, _)| (0..sections).contains(&(y - base)))
        .map(|(y, c)| ((y - base) as u8, c.as_slice()))
        .collect();
    (!entries.is_empty()).then(|| tall_entry_msg("MC189|Sec", cx, cz, &entries))
}

/// MC189|Sec: столбец (cx, cz), маска секций окна, данные (4096 × u16 LE) только непустых.
fn sections_packet(w: &World, cx: i32, cz: i32, base_cy: i32, idx: &[usize]) -> Vec<u8> {
    let mut mask: u16 = 0;
    let mut data = Vec::new();
    let mut col = None;
    for &i in idx {
        if let Some(c) = w.cube(cx, base_cy + i as i32, cz, &mut col) {
            if c.iter().any(|&b| b != AIR) {
                mask |= 1 << i;
                for b in c {
                    data.extend_from_slice(&b.to_le_bytes());
                }
            }
        }
    }
    let mut p = Buf::packet(0x3F);
    p.string("MC189|Sec").i32(cx).i32(cz).u16(mask).bytes(&data);
    p.take()
}

fn kick(tx: &UnboundedSender<Out>, text: &str) {
    send(tx, disconnect_play(text));
    let _ = tx.send(Out::Close);
}

#[cfg(test)]
mod hi_build_tests {
    use super::*;

    #[test]
    fn build_label_in_hi() {
        let mut b = Buf::default();
        b.i32(3).i32(8).i32(23).bytes(b"abcdef0123-202612100937");
        let mut r = proto::Reader::new(&b.0);
        assert_eq!((r.i32().unwrap(), r.i32().unwrap()), (3, 8));
        assert_eq!(hi_build(&mut r).as_deref(), Some("abcdef0123-202612100937"));
        // старый клиент: только версия и дальность
        let mut b = Buf::default();
        b.i32(3).i32(8);
        let mut r = proto::Reader::new(&b.0);
        r.i32().unwrap();
        r.i32().unwrap();
        assert_eq!(hi_build(&mut r), None);
        // мусор: длина больше данных / не печатные символы
        let mut b = Buf::default();
        b.i32(50).bytes(b"short");
        assert_eq!(hi_build(&mut proto::Reader::new(&b.0)), None);
        let mut b = Buf::default();
        b.i32(3).bytes(b"a\nb");
        assert_eq!(hi_build(&mut proto::Reader::new(&b.0)), None);
    }
}
