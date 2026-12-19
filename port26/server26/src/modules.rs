//! Модули сервера в server26 (docs/PORT-26.md §3): ТЕ ЖЕ библиотеки, что у сервера 1.8.9 (module-api ABI 3–13), без
//! пересборки — сервер даёт им ту же таблицу функций (`Host`) и переводит номера блоков 1.8.9 ↔ 26.x (`legacy.rs`).
//! Загрузка как у `server/src/modules.rs`: файл копируется в `module/.loaded/<имя>-N.<расш>`, экспорт `mc189_module`.
//!
//! Что пока не сделано на 26 (функция отвечает «нет»/0 и один раз пишет в журнал): инвентарь (get/set_slot), урон, звуки,
//! луч (raycast), виртуальные сущности и меню (entity_set, menu_open), скины, попадания, головы, HTTP, закреплённые
//! предметы, роли/зоны/выделение. Каждый — отдельный шаг переноса (docs/PORT26-NIGHT.md).

use std::{
    collections::HashSet,
    ffi::c_void,
    path::{Path, PathBuf},
    sync::{Arc, Mutex, OnceLock, RwLock},
};

use mc189_module_api::{ABI, ABI_MIN, ENTRY, Guard, Hit, Host, Item, ModuleVTable, PlayerInfo, Pos, Str};

use crate::{
    World,
    game::Out,
};

static W: OnceLock<Arc<World>> = OnceLock::new();
static MODS: RwLock<Vec<Loaded>> = RwLock::new(Vec::new());
static SEQ: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);
/// уже сказали в журнал «это на 26 пока не умею» (по имени функции)
static TOLD: Mutex<Option<HashSet<&'static str>>> = Mutex::new(None);

struct Ctx {
    id: Mutex<String>,
    commands: Mutex<Vec<(String, String)>>,
}

struct Loaded {
    id: String,
    abi: u32,
    version: String,
    vt: ModuleVTable,
    ctx: Box<Ctx>,
    host: Box<Host>,
    _lib: libloading::Library,
}
unsafe impl Send for Loaded {}
unsafe impl Sync for Loaded {}

pub fn dir() -> PathBuf {
    std::env::var("MC26_MODULES").unwrap_or_else(|_| "module".into()).into()
}

fn w() -> &'static Arc<World> {
    W.get().expect("modules::init")
}

pub fn init(world: Arc<World>) {
    let _ = W.set(world);
    let d = dir();
    std::fs::create_dir_all(&d).ok();
    let _ = std::fs::remove_dir_all(d.join(".loaded"));
    for e in std::fs::read_dir(&d).into_iter().flatten().flatten() {
        let p = e.path();
        if matches!(p.extension().and_then(|e| e.to_str()), Some("so" | "dll" | "dylib")) {
            match load(&p) {
                Ok(id) => println!("модуль {id}: загружен ({})", p.display()),
                Err(e) => println!("модуль {}: {e}", p.display()),
            }
        }
    }
}

fn load(file: &Path) -> Result<String, String> {
    let n = SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let stem = file.file_stem().and_then(|s| s.to_str()).unwrap_or("m");
    let ext = file.extension().and_then(|s| s.to_str()).unwrap_or("so");
    let loaded = dir().join(".loaded");
    std::fs::create_dir_all(&loaded).map_err(|e| e.to_string())?;
    let copy = loaded.join(format!("{stem}-{n}.{ext}"));
    std::fs::copy(file, &copy).map_err(|e| format!("копия: {e}"))?;
    let lib = unsafe { libloading::Library::new(&copy) }.map_err(|e| format!("загрузка: {e}"))?;
    let vt = unsafe {
        let f: libloading::Symbol<extern "C" fn() -> ModuleVTable> = lib.get(ENTRY).map_err(|_| "нет экспорта mc189_module".to_string())?;
        f()
    };
    if vt.abi < ABI_MIN || vt.abi > ABI {
        return Err(format!("версия API модуля {} — сервер понимает {ABI_MIN}…{ABI}", vt.abi));
    }
    let id = unsafe { vt.id.as_str() }.to_string();
    let version = unsafe { vt.version.as_str() }.to_string();
    if MODS.read().unwrap().iter().any(|m| m.id == id) {
        return Err(format!("модуль {id} уже загружен"));
    }
    let ctx = Box::new(Ctx { id: Mutex::new(id.clone()), commands: Mutex::new(Vec::new()) });
    let host = Box::new(host(&*ctx as *const Ctx as *mut c_void));
    (vt.enable)(vt.state, &*host);
    let abi = vt.abi;
    MODS.write().unwrap().push(Loaded { id: id.clone(), abi, version, vt, ctx, host, _lib: lib });
    Ok(id)
}

/// Список модулей: (id, версия, ABI).
pub fn list() -> Vec<(String, String, u32)> {
    MODS.read().unwrap().iter().map(|m| (m.id.clone(), m.version.clone(), m.abi)).collect()
}

// ---------- события сервера → модулям ----------

pub fn join(p: i32) {
    for m in MODS.read().unwrap().iter() {
        (m.vt.join)(m.vt.state, p);
    }
}
pub fn quit(p: i32) {
    for m in MODS.read().unwrap().iter() {
        (m.vt.quit)(m.vt.state, p);
    }
    set_hitbox(p, Vec::new()); // рамка — до выхода
}
/// true — модуль забрал сообщение (не показывать в чате).
pub fn chat(p: i32, msg: &str) -> bool {
    MODS.read().unwrap().iter().any(|m| (m.vt.chat)(m.vt.state, p, Str::new(msg)))
}
/// true — команду выполнил модуль.
pub fn command(p: i32, name: &str, args: &str) -> bool {
    MODS.read().unwrap().iter().any(|m| (m.vt.command)(m.vt.state, p, Str::new(name), Str::new(args)))
}
/// true — модуль запретил ломать (блок — в номерах 1.8.9).
pub fn block_break(p: i32, x: i32, y: i32, z: i32, old_name: &str) -> bool {
    let b = crate::legacy::get().old_id(old_name);
    MODS.read().unwrap().iter().any(|m| (m.vt.block_break)(m.vt.state, p, 0, x, y, z, b))
}
/// Спросить модули (регионы и т.п.), можно ли действие guard::*; true — ЗАПРЕЩЕНО (как server/src/modules.rs guard).
/// what — состояние блока/предмет 1.8.9 (id << 4 | meta или id).
pub fn guard(p: i32, act: u32, world: u32, at: [f64; 3], what: i32) -> bool {
    guard_full(p, act, world, at, [0.0; 3], what, "")
}
/// То же с «откуда» (MOVE, TELEPORT) и текстом (команда целиком, «tp»/«spawn»).
pub fn guard_full(p: i32, act: u32, world: u32, at: [f64; 3], from: [f64; 3], what: i32, text: &str) -> bool {
    let g = Guard { act, world, at, from, what, text: Str::new(text) };
    let no = MODS.read().unwrap().iter().filter(|m| m.abi >= 13).any(|m| (m.vt.guard)(m.vt.state, p, &g));
    if std::env::var("MC26_DEBUG_GUARD").is_ok() {
        println!("guard {act} мир {world} at {at:?} from {from:?} → {}", if no { "нельзя" } else { "можно" });
    }
    no
}
pub fn block_place(p: i32, x: i32, y: i32, z: i32, name: &str) -> bool {
    let b = crate::legacy::get().old_id(name);
    MODS.read().unwrap().iter().any(|m| (m.vt.block_place)(m.vt.state, p, 0, x, y, z, b))
}
pub fn plugin_message(p: i32, ch: &str, data: &[u8]) -> bool {
    MODS.read().unwrap().iter().filter(|m| m.abi >= 2).any(|m| (m.vt.plugin_message)(m.vt.state, p, Str::new(ch), data.as_ptr(), data.len()))
}
/// Клик по сущности модуля (0 — ПКМ, 1 — удар).
pub fn entity_click(owner: &str, p: i32, handle: u32, action: u32) -> bool {
    MODS.read().unwrap().iter().filter(|m| m.abi >= 4 && m.id == owner).any(|m| (m.vt.entity_click)(m.vt.state, p, handle, action))
}
pub fn menu_click(owner: &str, p: i32, menu: &str, slot: i32, button: u32, mode: u32) {
    for m in MODS.read().unwrap().iter().filter(|m| m.abi >= 4 && m.id == owner) {
        (m.vt.menu_click)(m.vt.state, p, Str::new(menu), slot, button, mode);
    }
}
pub fn menu_closed(owner: &str, p: i32, menu: &str) {
    for m in MODS.read().unwrap().iter().filter(|m| m.abi >= 4 && m.id == owner) {
        (m.vt.menu_closed)(m.vt.state, p, Str::new(menu));
    }
}
/// ПКМ предметом в руке (номера 1.8.9): true — модуль забрал действие.
pub fn use_item(p: i32, slot: usize, it: (i16, u8, i16)) -> bool {
    let item = Item::new(it.0, it.1, it.2);
    MODS.read().unwrap().iter().filter(|m| m.abi >= 2).any(|m| (m.vt.use_item)(m.vt.state, p, mc189_module_api::use_kind::RIGHT, slot as i32, item))
}
pub fn tick() {
    for m in MODS.read().unwrap().iter().filter(|m| m.abi >= 4) {
        (m.vt.tick)(m.vt.state);
    }
}
/// Команды модулей (для подсказок и /help).
pub fn help() -> Vec<(String, String)> {
    MODS.read().unwrap().iter().flat_map(|m| m.ctx.commands.lock().unwrap().clone()).collect()
}

// ---------- функции сервера для модулей ----------

fn not_yet(what: &'static str) {
    let mut t = TOLD.lock().unwrap();
    if t.get_or_insert_with(HashSet::new).insert(what) {
        println!("модули: {what} на 26.4.1 пока не сделано — ответ «нет»");
    }
}
fn s(x: Str) -> &'static str {
    unsafe { std::mem::transmute::<&str, &'static str>(x.as_str()) }
}
fn ctx_id(c: *mut c_void) -> String {
    unsafe { (*(c as *const Ctx)).id.lock().unwrap().clone() }
}
fn put(buf: *mut u8, cap: usize, text: &str) -> usize {
    let b = text.as_bytes();
    if !buf.is_null() && cap > 0 {
        let n = b.len().min(cap);
        unsafe { std::ptr::copy_nonoverlapping(b.as_ptr(), buf, n) };
    }
    b.len()
}

extern "C" fn h_log(c: *mut c_void, m: Str) {
    println!("[{}] {}", ctx_id(c), s(m));
}
extern "C" fn h_broadcast(_c: *mut c_void, m: Str) {
    w().broadcast(s(m));
}
/// Отправитель «консоль» у команд модулей (run_command(None, …)): ник CONSOLE, все права, ответы — в журнал (как 1.8.9).
pub const CONSOLE: i32 = -1;

extern "C" fn h_send_message(_c: *mut c_void, p: i32, m: Str) -> bool {
    if p == CONSOLE {
        println!("{}", crate::commands::plain(s(m)));
        return true;
    }
    w().send_to(p, Out::System(s(m).to_string()))
}
extern "C" fn h_player_name(_c: *mut c_void, p: i32, buf: *mut u8, cap: usize) -> usize {
    if p == CONSOLE {
        return put(buf, cap, "CONSOLE");
    }
    w().seen(p).map(|x| put(buf, cap, &x.name)).unwrap_or(0)
}
extern "C" fn h_player_pos(_c: *mut c_void, p: i32, out: *mut Pos) -> bool {
    let Some(x) = w().seen(p) else { return false };
    if !out.is_null() {
        unsafe { *out = Pos { world: x.wid, x: x.pos.x, y: x.pos.y, z: x.pos.z, yaw: x.yaw, pitch: x.pitch } };
    }
    true
}
extern "C" fn h_players(_c: *mut c_void, out: *mut i32, cap: usize) -> usize {
    let ids = w().player_ids();
    if !out.is_null() {
        for (i, id) in ids.iter().take(cap).enumerate() {
            unsafe { *out.add(i) = *id };
        }
    }
    ids.len()
}
extern "C" fn h_find_player(_c: *mut c_void, name: Str) -> i32 {
    w().find(s(name)).unwrap_or(-1)
}
extern "C" fn h_get_block(_c: *mut c_void, world: u32, x: i32, y: i32, z: i32) -> u32 {
    crate::legacy::get().old_id(&w().name_at(world, (x, y, z)))
}
extern "C" fn h_set_block(_c: *mut c_void, world: u32, x: i32, y: i32, z: i32, b: u32) -> bool {
    w().set_block(world, (x, y, z), &crate::legacy::get().new_name(b)).is_some()
}
extern "C" fn h_register_command(c: *mut c_void, name: Str, help: Str) {
    let ctx = unsafe { &*(c as *const Ctx) };
    ctx.commands.lock().unwrap().push((s(name).to_string(), s(help).to_string()));
}
extern "C" fn h_player_info(_c: *mut c_void, p: i32, out: *mut PlayerInfo) -> bool {
    if w().seen(p).is_none() {
        return false;
    }
    if !out.is_null() {
        // здоровье/голод/режим — когда перенесём выживание; сейчас все в творческом с полным здоровьем
        unsafe { *out = PlayerInfo { gamemode: 1, sneaking: false, held: 0, health: 20.0, max_health: 20.0 } };
    }
    true
}
extern "C" fn h_has_perm(_c: *mut c_void, p: i32, perm: Str) -> bool {
    w().has_perm(p, s(perm))
}
extern "C" fn h_action_bar(_c: *mut c_void, p: i32, m: Str) -> bool {
    if p == CONSOLE {
        println!("{}", crate::commands::plain(s(m)));
        return true;
    }
    w().send_to(p, Out::ActionBar(s(m).to_string()))
}
extern "C" fn h_title(_c: *mut c_void, p: i32, t: Str, sub: Str, stay: i32) -> bool {
    w().send_to(p, Out::Title(s(t).to_string(), s(sub).to_string(), stay))
}
extern "C" fn h_send_plugin(_c: *mut c_void, p: i32, ch: Str, d: *const u8, n: usize) -> bool {
    let data = if d.is_null() { Vec::new() } else { unsafe { std::slice::from_raw_parts(d, n) }.to_vec() };
    w().send_to(p, Out::Payload(s(ch).to_string(), data))
}
/// Команда от имени игрока — в очередь его соединения (Out::Command: ядро, потом модули, как набранная в чате) —
/// или консоли (p = −1): отдельным потоком, потому что модуль зовёт нас под MODS.read() (как 1.8.9 modules.rs).
extern "C" fn h_run_command(c: *mut c_void, p: i32, line: Str) -> bool {
    let line = s(line).trim().trim_start_matches('/').to_string();
    if line.is_empty() || line.len() > 256 {
        return false;
    }
    if p < 0 {
        println!("[{}] консоль: {line}", ctx_id(c));
        std::thread::spawn(move || crate::commands::console(w(), &line));
        return true;
    }
    w().send_to(p, Out::Command(line))
}
extern "C" fn h_client_y_base(_c: *mut c_void, _p: i32, out: *mut i32) -> bool {
    // высоких чанков нет — сдвига нет
    if !out.is_null() {
        unsafe { *out = 0 };
    }
    true
}

// ---------- ещё не перенесено: ответ «нет» + одна строка в журнал ----------
extern "C" fn n_get_slot(_c: *mut c_void, p: i32, slot: i32, out: *mut Item) -> bool {
    let Some(it) = (slot >= 0).then(|| w().invs.get(p, slot as usize)).flatten() else { return false };
    if !out.is_null() {
        unsafe { *out = it.map_or(Item::EMPTY, |(id, c, d)| Item::new(id, c, d)) };
    }
    true
}
extern "C" fn n_set_slot(_c: *mut c_void, p: i32, slot: i32, expect: i32, it: Item) -> bool {
    if slot < 0 {
        return false;
    }
    let v = (!it.is_empty()).then_some((it.id, it.count, it.damage));
    match w().invs.set_old(p, slot as usize, expect, v) {
        Some(pk) => w().send_to(p, Out::Packets(vec![pk])),
        None => false,
    }
}
extern "C" fn n_damage(_c: *mut c_void, p: i32, a: f32, why: Str) -> bool {
    if !a.is_finite() || a <= 0.0 {
        return false;
    }
    let why = if s(why).is_empty() { "погиб".to_string() } else { s(why).chars().take(100).collect() };
    w().send_to(p, Out::Damage(a, why))
}
/// Звук: имя 1.8.9 (random.click…) → имя 26.x; кто в мире и ближе range — слышит.
extern "C" fn n_sound(_c: *mut c_void, wid: u32, x: f64, y: f64, z: f64, n: Str, v: f32, p: f32, range: f64) {
    if ![x, y, z, range].iter().all(|q| q.is_finite()) {
        return;
    }
    let pk = sound_packet(s(n), x, y, z, v, p);
    for id in w().player_ids() {
        if let Some(st) = w().seen(id).filter(|st| st.wid == wid) {
            let (dx, dy, dz) = (st.pos.x - x, st.pos.y - y, st.pos.z - z);
            if dx * dx + dy * dy + dz * dz <= range * range {
                w().send_to(id, Out::Packets(vec![pk.clone()]));
            }
        }
    }
}
extern "C" fn n_raycast(_c: *mut c_void, wid: u32, x: f64, y: f64, z: f64, dx: f64, dy: f64, dz: f64, max: f64, except: i32, out: *mut Hit) -> u32 {
    let h = crate::ray::cast(w(), wid, [x, y, z], [dx, dy, dz], max, except);
    if !out.is_null() {
        unsafe { *out = h };
    }
    h.kind
}
extern "C" fn n_sound_to(_c: *mut c_void, p: i32, x: f64, y: f64, z: f64, n: Str, v: f32, q: f32) -> bool {
    w().send_to(p, Out::Packets(vec![sound_packet(s(n), x, y, z, v, q)]))
}

/// Имена звуков 1.8.9 → 26.x (что зовут модули; прочие — как есть, «minecraft:<имя>»).
fn sound_name(n: &str) -> String {
    let m = match n {
        "random.click" => "ui.button.click",
        "random.levelup" => "entity.player.levelup",
        "random.orb" => "entity.experience_orb.pickup",
        "random.pop" => "entity.item.pickup",
        "random.anvil_land" => "block.anvil.land",
        "random.chestopen" => "block.chest.open",
        "random.chestclosed" => "block.chest.close",
        "random.door_open" => "block.wooden_door.open",
        "random.door_close" => "block.wooden_door.close",
        "random.explode" => "entity.generic.explode",
        "random.successful_hit" => "entity.arrow.hit_player",
        "random.bow" => "entity.arrow.shoot",
        "random.break" => "entity.item.break",
        "mob.endermen.portal" => "entity.enderman.teleport",
        "mob.villager.yes" => "entity.villager.yes",
        "mob.villager.no" => "entity.villager.no",
        "fireworks.launch" => "entity.firework_rocket.launch",
        "fireworks.blast" => "entity.firework_rocket.blast",
        n if n.starts_with("note.") => return format!("minecraft:block.note_block.{}", &n[5..]),
        n => n,
    };
    if m.contains(':') { m.to_string() } else { format!("minecraft:{m}") }
}

fn sound_packet(n: &str, x: f64, y: f64, z: f64, v: f32, p: f32) -> azalea_protocol::packets::game::ClientboundGamePacket {
    use azalea_protocol::packets::{Packet, game::c_sound::{ClientboundSound, SoundSource}};
    let id = sound_name(n).parse().unwrap_or_else(|_| "minecraft:ui.button.click".parse().unwrap());
    ClientboundSound {
        sound: azalea_registry::Holder::Direct(azalea_registry::holder::sound::CustomSound { sound_id: id, range: None }),
        source: SoundSource::Master,
        x: (x * 8.0) as i32,
        y: (y * 8.0) as i32,
        z: (z * 8.0) as i32,
        volume: v,
        pitch: p.clamp(0.5, 2.0),
        seed: 0,
    }
    .into_variant()
}
extern "C" fn n_entity_set(c: *mut c_void, h: u32, spec: Str) -> u32 {
    crate::lobby::set(w(), &ctx_id(c), h, s(spec))
}
extern "C" fn n_entity_remove(c: *mut c_void, h: u32) -> bool {
    crate::lobby::remove(w(), &ctx_id(c), h)
}
extern "C" fn n_menu_open(c: *mut c_void, p: i32, spec: Str) -> bool {
    let owner = ctx_id(c);
    match crate::menus::open(&owner, p, s(spec)) {
        Ok((packets, replaced)) => {
            // чужое меню заменено — его модулю событие (своё модуль сменил сам)
            if let Some((o, id)) = replaced {
                menu_closed(&o, p, &id);
            }
            w().send_to(p, Out::Packets(packets))
        }
        Err(e) => {
            println!("[{owner}] {e}");
            false
        }
    }
}
extern "C" fn n_menu_close(c: *mut c_void, p: i32) -> bool {
    match crate::menus::close(&ctx_id(c), p) {
        Some(pk) => w().send_to(p, Out::Packets(vec![pk])),
        None => false,
    }
}
/// Подменить скин игрока на время (тело как MC189|Skin 1.8.9; пусто — вернуть свой) — всем (skins.rs).
extern "C" fn n_set_skin(_c: *mut c_void, p: i32, d: *const u8, n: usize) -> bool {
    let data = if d.is_null() || n == 0 { &[][..] } else { unsafe { std::slice::from_raw_parts(d, n) } };
    match crate::skins::set_override(p, data) {
        Ok(Some(b)) => {
            w().payload_all(crate::skins::CHANNEL, &b);
            true
        }
        Ok(None) => true,
        Err(()) => false,
    }
}
extern "C" fn n_set_nametag(_c: *mut c_void, p: i32, visible: bool) -> bool {
    let Some(st) = w().seen(p) else { return false };
    w().set_tag_hidden(&st.name, !visible);
    true
}
/// Модули, которые разбирают попадания сами (claim_hits, ABI 6). Оружия на 26.4.1 пока нет — попаданием считается
/// удар рукой по игроку (melee_hit): так «Хамелеон» ловит прячущихся до переноса огнестрела.
static CLAIMS: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());
extern "C" fn n_claim_hits(c: *mut c_void, on: bool) {
    let id = ctx_id(c);
    let mut v = CLAIMS.lock().unwrap();
    v.retain(|x| *x != id);
    if on {
        v.push(id);
    }
}
/// Какой-то модуль забрал попадания (мини-режим вроде «Хамелеона»).
pub fn hits_claimed() -> bool {
    !CLAIMS.lock().unwrap().is_empty()
}
/// Удар рукой игрока shooter по игроку target (точка — середина цели): модулям, что забрали попадания; true — забрали
/// (урон от удара не наносить).
pub fn melee_hit(shooter: i32, target: i32, at: [f64; 3], dist: f64) -> bool {
    let owners = CLAIMS.lock().unwrap().clone();
    if owners.is_empty() {
        return false;
    }
    let h = Hit { kind: Hit::PLAYER, player: target, head: false, x: at[0], y: at[1], z: at[2], dist, ..Hit::default() };
    for m in MODS.read().unwrap().iter().filter(|m| m.abi >= 6 && owners.contains(&m.id)) {
        (m.vt.bullet_hit)(m.vt.state, shooter, &h);
    }
    true
}
extern "C" fn n_report_hit(_c: *mut c_void, _p: i32, _h: *const Hit) -> bool {
    false
}
/// Своя рамка игрока (set_hitbox, ABI 6): коробки от ног x0 y0 z0 x1 y1 z1 — прячущийся «Хамелеона» по росту и позе.
/// Её одну видят луч (ray::cast) и удар рукой (game.rs: удар по рамке); пусто — обычная 0,6×1,8.
static HITBOX: Mutex<Option<std::collections::HashMap<i32, Vec<[f64; 6]>>>> = Mutex::new(None);
extern "C" fn n_set_hitbox(_c: *mut c_void, p: i32, d: *const f64, n: usize) -> bool {
    let v: Vec<[f64; 6]> = if d.is_null() || n == 0 { Vec::new() } else { unsafe { std::slice::from_raw_parts(d as *const [f64; 6], n.min(64)) }.to_vec() };
    w().seen(p).is_some() && set_hitbox(p, v)
}
/// Поставить (пусто — снять) рамку; false — не числа.
pub fn set_hitbox(p: i32, v: Vec<[f64; 6]>) -> bool {
    if v.iter().flatten().any(|x| !x.is_finite()) {
        return false;
    }
    let mut m = HITBOX.lock().unwrap();
    let m = m.get_or_insert_with(Default::default);
    if v.is_empty() {
        m.remove(&p);
    } else {
        m.insert(p, v);
    }
    true
}
/// Своя рамка игрока, если модуль её поставил.
pub fn hitbox(p: i32) -> Option<Vec<[f64; 6]>> {
    HITBOX.lock().unwrap().as_ref().and_then(|m| m.get(&p).cloned())
}
/// Молча сделать с игроком (module-api): 0 вылечить, 1 очистить инвентарь, 2 режим игры, 3 в точку его мира, 4 бессмертие.
extern "C" fn n_player_op(_c: *mut c_void, p: i32, op: u32, a: f64, b: f64, d: f64) -> bool {
    if ![a, b, d].iter().all(|v| v.is_finite()) || w().seen(p).is_none() {
        return false;
    }
    match op {
        0 => w().send_to(p, Out::Heal(a.max(0.0) as f32)),
        4 => w().send_to(p, Out::Immortal(a != 0.0)),
        1 => {
            let pk: Vec<_> = (0..crate::inv::SLOTS).filter_map(|s| w().invs.set_old(p, s, i32::MIN, None)).collect();
            w().send_to(p, Out::Packets(pk))
        }
        2 if (0.0..=3.0).contains(&a) => w().send_to(p, Out::GameMode(a as u8)),
        3 => w().send_to(p, Out::Teleport(a, b, d)),
        // 3 и номер мира + 1 старшими битами — в точку другого мира (как Server::move_to_world 1.8.9)
        _ if op & 0xFF == 3 && op >> 8 >= 1 => w().send_to(p, Out::MoveWorld((op >> 8) - 1, a, b, d)),
        _ => false,
    }
}
extern "C" fn n_give_head(_c: *mut c_void, p: i32, hash: Str, name: Str, count: u8) -> bool {
    let spec = serde_json::json!({"slot": 0, "head": s(hash), "name": s(name), "count": count.max(1)});
    match w().invs.give_head(p, &spec, s(hash)) {
        Some(pk) => w().send_to(p, Out::Packets(vec![pk])),
        None => false,
    }
}
/// ABI 9: ждущие ответа HTTP-запросы (http.rs): номер → куда отдать (код, тип, тело).
pub type HttpOut = (u16, String, Vec<u8>);
static HTTP: std::sync::Mutex<Option<std::collections::HashMap<u64, tokio::sync::oneshot::Sender<HttpOut>>>> = std::sync::Mutex::new(None);
static HTTP_SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(1);

/// HTTP-запрос модулям (из потока для блокирующих дел); None — ни один не взялся.
pub fn http(method: &str, path: &str, auth: &str, body: &[u8]) -> Option<tokio::sync::oneshot::Receiver<HttpOut>> {
    let id = HTTP_SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let (tx, rx) = tokio::sync::oneshot::channel();
    HTTP.lock().unwrap().get_or_insert_with(Default::default).insert(id, tx);
    let taken = MODS.read().unwrap().iter().filter(|m| m.abi >= 9).any(|m| (m.vt.http)(m.vt.state, id, Str::new(method), Str::new(path), Str::new(auth), body.as_ptr(), body.len()));
    if !taken {
        HTTP.lock().unwrap().get_or_insert_with(Default::default).remove(&id);
        return None;
    }
    Some(rx)
}

/// Запрос истёк — забыть.
pub fn http_forget_old(keep: usize) {
    if let Some(m) = HTTP.lock().unwrap().as_mut() {
        m.retain(|_, tx| !tx.is_closed());
        if m.len() > keep {
            m.clear();
        }
    }
}

extern "C" fn n_http_reply(_c: *mut c_void, id: u64, status: u16, ct: Str, b: *const u8, n: usize) -> bool {
    let Some(tx) = HTTP.lock().unwrap().as_mut().and_then(|m| m.remove(&id)) else { return false };
    let body = if b.is_null() || n == 0 { Vec::new() } else { unsafe { std::slice::from_raw_parts(b, n) }.to_vec() };
    tx.send((status, s(ct).to_string(), body)).is_ok()
}
extern "C" fn n_lock_items(c: *mut c_void, p: i32, spec: Str) -> bool {
    match w().invs.lock(p, s(spec)) {
        Ok(pk) => w().send_to(p, Out::Packets(pk)),
        Err(e) => {
            println!("[{}] lock_items: {e}", ctx_id(c));
            false
        }
    }
}
extern "C" fn n_locked_at(_c: *mut c_void, p: i32, slot: i32) -> i32 {
    // как h_locked_at 1.8.9: slot — ячейка ОКНА (хотбар 36..44), ответ — номер в списке lock_items, иначе −1
    usize::try_from(slot).ok().and_then(|s| w().invs.locked_index(p, s)).map_or(-1, |i| i as i32)
}
extern "C" fn n_head_at(_c: *mut c_void, p: i32, slot: i32, buf: *mut u8, cap: usize) -> usize {
    if slot < 0 {
        return 0;
    }
    w().invs.head_at(p, slot as usize).map(|h| put(buf, cap, &h)).unwrap_or(0)
}
extern "C" fn h_roles_set(c: *mut c_void, json: Str) -> bool {
    w().roles_set(&ctx_id(c), s(json))
}
extern "C" fn n_roles_info(_c: *mut c_void, buf: *mut u8, cap: usize) -> usize {
    put(buf, cap, &w().roles_info())
}
/// Что действует на игрока в зоне (модуль регионов): запреты (bits) для zone_bits и эффекты зоны (zone.rs) — игроку.
extern "C" fn n_zone_set(c: *mut c_void, p: i32, json: Str) -> bool {
    let t = s(json);
    let bits = if t.is_empty() {
        w().send_to(p, crate::game::Out::Zone(Default::default()));
        0
    } else {
        match serde_json::from_str::<serde_json::Value>(t) {
            Ok(v) => {
                w().send_to(p, crate::game::Out::Zone(crate::zone::Fx::parse(&v)));
                v["bits"].as_u64().unwrap_or(0)
            }
            Err(e) => {
                println!("[{}] zone_set: {e}", ctx_id(c));
                return false;
            }
        }
    };
    w().zones.lock().unwrap().insert(p, bits);
    true
}
extern "C" fn n_zone_bits(_c: *mut c_void, p: i32) -> u64 {
    w().zones.lock().unwrap().get(&p).copied().unwrap_or(0)
}
/// Выделение редактора мира (ABI 13): x1 y1 z1 x2 y2 z2; false — выделено не всё (selection.rs).
extern "C" fn n_selection(_c: *mut c_void, p: i32, out: *mut i32) -> bool {
    let Some([a, b]) = crate::selection::get(p) else { return false };
    for (i, v) in a.into_iter().chain(b).enumerate() {
        unsafe { *out.add(i) = v };
    }
    true
}
extern "C" fn n_selection_set(_c: *mut c_void, p: i32, a: *const i32, b: *const i32) -> bool {
    let one = |v: *const i32| (!v.is_null()).then(|| unsafe { *(v as *const [i32; 3]) });
    crate::selection::set(w(), p, one(a), one(b));
    true
}

fn host(ctx: *mut c_void) -> Host {
    Host {
        abi: ABI,
        ctx,
        log: h_log,
        broadcast: h_broadcast,
        send_message: h_send_message,
        player_name: h_player_name,
        player_pos: h_player_pos,
        players: h_players,
        find_player: h_find_player,
        get_block: h_get_block,
        set_block: h_set_block,
        register_command: h_register_command,
        player_info: h_player_info,
        has_perm: h_has_perm,
        action_bar: h_action_bar,
        get_slot: n_get_slot,
        set_slot: n_set_slot,
        damage_player: n_damage,
        play_sound: n_sound,
        raycast: n_raycast,
        send_plugin: h_send_plugin,
        play_sound_to: n_sound_to,
        client_y_base: h_client_y_base,
        entity_set: n_entity_set,
        entity_remove: n_entity_remove,
        menu_open: n_menu_open,
        menu_close: n_menu_close,
        run_command: h_run_command,
        set_skin: n_set_skin,
        set_nametag: n_set_nametag,
        claim_hits: n_claim_hits,
        report_hit: n_report_hit,
        set_hitbox: n_set_hitbox,
        player_op: n_player_op,
        give_head: n_give_head,
        http_reply: n_http_reply,
        lock_items: n_lock_items,
        locked_at: n_locked_at,
        head_at: n_head_at,
        roles_set: h_roles_set,
        roles_info: n_roles_info,
        zone_set: n_zone_set,
        zone_bits: n_zone_bits,
        selection: n_selection,
        selection_set: n_selection_set,
        title: h_title,
    }
}

#[allow(dead_code)]
fn _guard_type_used(_: Guard) {}
