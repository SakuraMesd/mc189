//! Модули сервера: динамические библиотеки из папки module/ (как плагины), C-интерфейс — крейт mc189-module-api.
//! Файл копируется в module/.loaded/<имя>-N.<расш> и грузится оттуда — оригинал можно заменять на живом сервере,
//! потом `module reload` в консоли. Список и вызовы — под RwLock: обработчики идут параллельно, перезагрузка ждёт их.

use crate::{Shared, World};
use mc189_module_api::{Guard, Hit, Host, Item, ModuleVTable, PlayerInfo, Pos, Str, ABI, ABI_MIN, ENTRY};
use std::ffi::c_void;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock, RwLock};

static SH: OnceLock<Arc<Shared>> = OnceLock::new();
static MODS: RwLock<Vec<Loaded>> = RwLock::new(Vec::new());
static SEQ: std::sync::atomic::AtomicU32 = std::sync::atomic::AtomicU32::new(0);

/// Контекст модуля на стороне сервера.
struct Ctx {
    id: Mutex<String>,
    commands: Mutex<Vec<(String, String)>>,
    /// модуль ставил временные скины или скрывал ники (ABI 5): при выгрузке вернуть всем своё
    skins: std::sync::atomic::AtomicBool,
    /// закреплял предметы (lock_items) — снять при выгрузке
    locks: std::sync::atomic::AtomicBool,
    /// раздаёт права и вид ников (ABI 12) — снять при выгрузке
    roles: std::sync::atomic::AtomicBool,
    /// задавал зоны (ABI 13) — снять при выгрузке
    zones: std::sync::atomic::AtomicBool,
}

struct Loaded {
    id: String,
    /// версия API модуля: у ABI 3 нет событий лобби и tick (поля таблицы за plugin_message не читать)
    abi: u32,
    version: String,
    file: PathBuf,
    vt: ModuleVTable,
    ctx: Box<Ctx>,
    host: Box<Host>,
    _lib: libloading::Library, // последним: код модуля жив, пока жива таблица
}

unsafe impl Send for Loaded {}
unsafe impl Sync for Loaded {}

pub fn dir() -> PathBuf {
    std::env::var("MC189_MODULES").unwrap_or_else(|_| "module".into()).into()
}

fn is_lib(p: &Path) -> bool {
    matches!(p.extension().and_then(|e| e.to_str()), Some("so" | "dll" | "dylib"))
}

/// Запуск: запомнить сервер, загрузить все модули.
pub fn init(sh: Arc<Shared>) {
    let _ = SH.set(sh);
    let d = dir();
    std::fs::create_dir_all(&d).ok();
    let _ = std::fs::remove_dir_all(d.join(".loaded"));
    load_all();
}

fn load_all() {
    let mut files: Vec<PathBuf> = std::fs::read_dir(dir()).map(|r| r.flatten().map(|e| e.path()).filter(|p| p.is_file() && is_lib(p)).collect()).unwrap_or_default();
    files.sort();
    for f in files {
        if let Err(e) = load(&f) {
            println!("[модули] {}: {e}", f.display());
        }
    }
}

fn load(file: &Path) -> Result<String, String> {
    let loaded_dir = dir().join(".loaded");
    std::fs::create_dir_all(&loaded_dir).map_err(|e| e.to_string())?;
    let n = SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let stem = file.file_stem().and_then(|s| s.to_str()).unwrap_or("module");
    let ext = file.extension().and_then(|s| s.to_str()).unwrap_or("so");
    let copy = loaded_dir.join(format!("{stem}-{n}.{ext}"));
    std::fs::copy(file, &copy).map_err(|e| format!("копия: {e}"))?;
    let lib = unsafe { libloading::Library::new(&copy) }.map_err(|e| format!("загрузка: {e}"))?;
    let vt: ModuleVTable = unsafe {
        let f: libloading::Symbol<extern "C" fn() -> ModuleVTable> = lib.get(ENTRY).map_err(|_| "нет экспорта mc189_module (это не модуль?)".to_string())?;
        f()
    };
    if !(ABI_MIN..=ABI).contains(&vt.abi) {
        return Err(format!("версия API {} (сервер — {ABI_MIN}…{ABI}): пересоберите модуль", vt.abi));
    }
    let abi = vt.abi;
    let id = unsafe { vt.id.as_str() }.to_string();
    let version = unsafe { vt.version.as_str() }.to_string();
    if MODS.read().unwrap().iter().any(|m| m.id == id) {
        (vt.drop)(vt.state);
        return Err(format!("модуль {id} уже загружен"));
    }
    let mut ctx = Box::new(Ctx { id: Mutex::new(id.clone()), commands: Mutex::new(Vec::new()), skins: Default::default(), locks: Default::default(), roles: Default::default(), zones: Default::default() });
    let host = Box::new(Host {
        abi: ABI,
        ctx: &mut *ctx as *mut Ctx as *mut c_void,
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
        get_slot: h_get_slot,
        set_slot: h_set_slot,
        damage_player: h_damage_player,
        play_sound: h_play_sound,
        raycast: h_raycast,
        send_plugin: h_send_plugin,
        play_sound_to: h_play_sound_to,
        client_y_base: h_client_y_base,
        entity_set: h_entity_set,
        entity_remove: h_entity_remove,
        menu_open: h_menu_open,
        menu_close: h_menu_close,
        run_command: h_run_command,
        set_skin: h_set_skin,
        set_nametag: h_set_nametag,
        claim_hits: h_claim_hits,
        report_hit: h_report_hit,
        set_hitbox: h_set_hitbox,
        player_op: h_player_op,
        give_head: h_give_head,
        http_reply: h_http_reply,
        lock_items: h_lock_items,
        locked_at: h_locked_at,
        head_at: h_head_at,
        roles_set: h_roles_set,
        roles_info: h_roles_info,
        zone_set: h_zone_set,
        zone_bits: h_zone_bits,
        selection: h_selection,
        selection_set: h_selection_set,
        title: h_title,
    });
    (vt.enable)(vt.state, &*host);
    println!("[модули] {id} {version} ← {}", file.display());
    MODS.write().unwrap().push(Loaded { id: id.clone(), abi, version, file: file.to_path_buf(), vt, ctx, host, _lib: lib });
    Ok(id)
}

/// Кто разбирает попадания пуль (ABI 6, claim_hits) и сами попадания — до ближайшего тика: оружие стреляет из своего
/// потока, звать другой модуль прямо оттуда нельзя (замки).
static CLAIM: Mutex<Option<String>> = Mutex::new(None);
static HITS: Mutex<Vec<(i32, Hit)>> = Mutex::new(Vec::new());

/// Попадания пуль сейчас разбирает модуль — на сервере идёт мини-режим.
pub fn hits_claimed() -> bool {
    CLAIM.lock().unwrap().is_some()
}

fn unload_one(m: Loaded) {
    (m.vt.disable)(m.vt.state);
    {
        let mut c = CLAIM.lock().unwrap();
        if c.as_ref() == Some(&m.id) {
            *c = None;
        }
    }
    crate::lobby::drop_owner(sh(), &m.id); // его голограммы, НПС и меню
    if m.ctx.locks.load(std::sync::atomic::Ordering::Relaxed) {
        for p in sh().players.lock().unwrap().values_mut() {
            p.locks = Default::default();
            p.pending.push(Pending::Locks(Default::default()));
        }
    }
    if m.ctx.skins.load(std::sync::atomic::Ordering::Relaxed) {
        crate::clear_overrides(sh()); // его белые скины и скрытые ники, если сам не вернул
    }
    if m.ctx.zones.load(std::sync::atomic::Ordering::Relaxed) {
        for p in sh().players.lock().unwrap().values_mut() {
            p.zone_fx = Default::default();
            p.pending.push(Pending::Zone(Default::default()));
        }
    }
    if m.ctx.roles.load(std::sync::atomic::Ordering::Relaxed) {
        sh().perms.lock().unwrap().set_roles(None);
        crate::restyle(sh());
    }
    (m.vt.drop)(m.vt.state);
    drop(m.host);
    drop(m.ctx);
    let copy_note = m.file.display().to_string();
    drop(m._lib);
    println!("[модули] {} выгружен ({copy_note})", m.id);
}

/// Консоль: module list | reload [id] | load <файл> | unload <id>.
pub fn console(args: &[&str]) {
    match args.first().copied().unwrap_or("list") {
        "list" => {
            let ms = MODS.read().unwrap();
            println!("[модули] загружено {} (папка {}):", ms.len(), dir().display());
            for m in ms.iter() {
                let cmds: Vec<String> = m.ctx.commands.lock().unwrap().iter().map(|c| format!("/{}", c.0)).collect();
                println!("  {} {} — {} {}", m.id, m.version, m.file.display(), cmds.join(" "));
            }
        }
        "reload" => {
            let target = args.get(1).map(|s| s.to_string());
            let old: Vec<Loaded> = {
                let mut ms = MODS.write().unwrap();
                let all = std::mem::take(&mut *ms);
                // цель — id модуля или имя его файла (libcredits.so): выкладка знает файлы, а не id
                let (out, keep): (Vec<_>, Vec<_>) = all.into_iter().partition(|m| {
                    target.as_ref().map_or(true, |t| &m.id == t || m.file.file_name().and_then(|f| f.to_str()) == Some(t.as_str()))
                });
                *ms = keep;
                out
            };
            if old.is_empty() && target.is_some() {
                return println!("[модули] нет модуля {}", target.unwrap());
            }
            let files: Vec<PathBuf> = old.iter().map(|m| m.file.clone()).collect();
            for m in old {
                unload_one(m);
            }
            if target.is_none() {
                load_all(); // все файлы папки, включая новые
            } else {
                for f in files {
                    if let Err(e) = load(&f) {
                        println!("[модули] {}: {e}", f.display());
                    }
                }
            }
        }
        "load" => {
            let Some(f) = args.get(1) else { return println!("module load <файл в папке module>") };
            let p = if Path::new(f).is_absolute() { PathBuf::from(f) } else { dir().join(f) };
            match load(&p) {
                Ok(id) => println!("[модули] {id} загружен"),
                Err(e) => println!("[модули] {e}"),
            }
        }
        "unload" => {
            let Some(id) = args.get(1) else { return println!("module unload <id>") };
            let m = {
                let mut ms = MODS.write().unwrap();
                ms.iter().position(|m| m.id == *id).map(|i| ms.remove(i))
            };
            match m {
                Some(m) => unload_one(m),
                None => println!("[модули] нет модуля {id}"),
            }
        }
        _ => println!("module list | reload [id] | load <файл> | unload <id>"),
    }
}

/// Остановка сервера: выключить модули.
pub fn shutdown() {
    let all = std::mem::take(&mut *MODS.write().unwrap());
    for m in all {
        unload_one(m);
    }
}

// ---------- события ----------

/// Команда игрока: true — модуль её обработал.
pub fn command(p: i32, name: &str, args: &str) -> bool {
    let ms = MODS.read().unwrap();
    ms.iter().any(|m| (m.vt.command)(m.vt.state, p, Str::new(name), Str::new(args)))
}

/// Строки для /help от модулей.
pub fn help() -> Vec<(String, String)> {
    MODS.read().unwrap().iter().flat_map(|m| m.ctx.commands.lock().unwrap().clone()).collect()
}

pub fn join(p: i32) {
    for m in MODS.read().unwrap().iter() {
        (m.vt.join)(m.vt.state, p);
    }
}

pub fn quit(p: i32) {
    for m in MODS.read().unwrap().iter() {
        (m.vt.quit)(m.vt.state, p);
    }
}

/// true — отменить сообщение.
pub fn chat(p: i32, msg: &str) -> bool {
    MODS.read().unwrap().iter().any(|m| (m.vt.chat)(m.vt.state, p, Str::new(msg)))
}

/// true — запретить.
pub fn block_break(p: i32, w: usize, x: i32, y: i32, z: i32, old: u16) -> bool {
    MODS.read().unwrap().iter().any(|m| (m.vt.block_break)(m.vt.state, p, w as u32, x, y, z, old as u32))
}

pub fn block_place(p: i32, w: usize, x: i32, y: i32, z: i32, b: u16) -> bool {
    MODS.read().unwrap().iter().any(|m| (m.vt.block_place)(m.vt.state, p, w as u32, x, y, z, b as u32))
}

/// ABI 13: можно ли игроку это сделать; true — какой-то модуль запретил.
pub fn guard(p: i32, g: &Guard) -> bool {
    MODS.read().unwrap().iter().filter(|m| m.abi >= 13).any(|m| (m.vt.guard)(m.vt.state, p, g))
}

/// Предмет в руке использован (kind — mc189_module_api::use_kind); true — модуль забрал действие.
pub fn use_item(p: i32, kind: u32, slot: usize, it: crate::inventory::Item) -> bool {
    let item = Item::new(it.0, it.1, it.2);
    MODS.read().unwrap().iter().any(|m| (m.vt.use_item)(m.vt.state, p, kind, slot as i32, item))
}

/// Пакет 0x17 со своим каналом; true — кто-то из модулей обработал.
pub fn plugin_message(p: i32, ch: &str, data: &[u8]) -> bool {
    MODS.read().unwrap().iter().any(|m| (m.vt.plugin_message)(m.vt.state, p, Str::new(ch), data.as_ptr(), data.len()))
}

/// ABI 9: ждущие ответа HTTP-запросы (http.rs): номер → куда отдать (код, тип, тело).
pub type HttpOut = (u16, String, Vec<u8>);
static HTTP: Mutex<Option<std::collections::HashMap<u64, tokio::sync::oneshot::Sender<HttpOut>>>> = Mutex::new(None);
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

extern "C" fn h_http_reply(_c: *mut c_void, id: u64, status: u16, ct: Str, b: *const u8, n: usize) -> bool {
    let Some(tx) = HTTP.lock().unwrap().as_mut().and_then(|m| m.remove(&id)) else { return false };
    let body = if b.is_null() || n == 0 { Vec::new() } else { unsafe { std::slice::from_raw_parts(b, n) }.to_vec() };
    tx.send((status, unsafe { ct.as_str() }.to_string(), body)).is_ok()
}

/// ABI 4: клик по сущности модуля owner.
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

/// Тик модулей ABI 4 (поток lobby-tick, 20 раз в секунду).
pub fn tick() {
    let hits = std::mem::take(&mut *HITS.lock().unwrap());
    if !hits.is_empty() {
        let owner = CLAIM.lock().unwrap().clone();
        for m in MODS.read().unwrap().iter().filter(|m| m.abi >= 6 && Some(&m.id) == owner.as_ref()) {
            for (p, h) in &hits {
                (m.vt.bullet_hit)(m.vt.state, *p, h);
            }
        }
    }
    for m in MODS.read().unwrap().iter().filter(|m| m.abi >= 4) {
        (m.vt.tick)(m.vt.state);
    }
}

// ---------- очередь действий модулей для соединения игрока ----------
// Здоровье и инвентарь ведёт соединение игрока (Conn) в своём потоке. Модуль (из любого потока) кладёт действие в
// очередь игрока (Player::pending), соединение забирает её после каждого пакета клиента (клиент шлёт их 20 раз в секунду).

pub enum Pending {
    /// урон и причина смерти
    Damage(f32, String),
    /// команда от имени игрока (run_command, ABI 4) — с его правами
    Command(String),
    /// ячейка окна, ожидаемый id (i32::MIN — не проверять, −1 — пусто), новый предмет
    Slot(usize, i32, Option<crate::inventory::Item>),
    /// положить в инвентарь, куда влезет (ABI 8, give_head); не влезло — пропадает (место проверяют до)
    Give(crate::inventory::Item),
    /// закреплённые предметы хотбара (ABI 10, locks.rs): новый набор, пустой — снять
    Locks(Arc<Vec<crate::locks::Lock>>),
    /// что действует на игрока в зоне (ABI 13, zone.rs)
    Zone(Arc<crate::zone::Zone>),
    /// точки выделения редактора мира (ABI 13); None — оставить прежнюю
    Select(Option<[i32; 3]>, Option<[i32; 3]>),
}

fn slot_id(it: Option<crate::inventory::Item>) -> i32 {
    it.map_or(-1, |i| i.0 as i32)
}

/// Применить к инвентарю соединения отложенные записи ячеек; вернуть пакеты Set Slot. Урон остаётся в очереди.
pub fn apply_slots(pending: &mut Vec<Pending>, inv: &mut crate::inventory::Inv) -> Vec<Vec<u8>> {
    let mut out = Vec::new();
    pending.retain(|op| match op {
        Pending::Slot(slot, expect, it) => {
            if *expect == i32::MIN || slot_id(inv.s[*slot]) == *expect {
                inv.s[*slot] = *it;
            }
            out.push(crate::survival::set_slot(0, *slot as i16, inv.s[*slot]));
            false
        }
        Pending::Give(it) => {
            inv.add(*it);
            out.push(crate::survival::window_items(inv));
            false
        }
        Pending::Damage(..) | Pending::Command(..) | Pending::Locks(..) | Pending::Zone(..) | Pending::Select(..) => true,
    });
    out
}

// ---------- функции сервера для модулей ----------

fn sh() -> &'static Arc<Shared> {
    SH.get().expect("modules::init")
}

fn ctx_id(c: *mut c_void) -> String {
    unsafe { &*(c as *const Ctx) }.id.lock().unwrap().clone()
}

// ---------- ABI 4: лобби ----------

extern "C" fn h_entity_set(c: *mut c_void, handle: u32, spec: Str) -> u32 {
    crate::lobby::set(sh(), &ctx_id(c), handle, unsafe { spec.as_str() })
}

extern "C" fn h_entity_remove(c: *mut c_void, handle: u32) -> bool {
    crate::lobby::remove(&ctx_id(c), handle)
}

extern "C" fn h_menu_open(c: *mut c_void, p: i32, spec: Str) -> bool {
    crate::lobby::menu_open(sh(), &ctx_id(c), p, unsafe { spec.as_str() })
}

extern "C" fn h_menu_close(c: *mut c_void, p: i32) -> bool {
    crate::lobby::menu_close(sh(), &ctx_id(c), p)
}

/// Команда от имени игрока (в очередь его соединения — выполнится с его правами) или консоли (p = −1, сразу).
extern "C" fn h_run_command(c: *mut c_void, p: i32, line: Str) -> bool {
    let line = unsafe { line.as_str() }.trim().trim_start_matches('/').to_string();
    if line.is_empty() || line.len() > 256 {
        return false;
    }
    if p < 0 {
        println!("[{}] консоль: {line}", ctx_id(c));
        // не из потока модуля под замком MODS на чтение: консоль может перезагрузить модули (запись) — отдельный поток
        let s = sh().clone();
        std::thread::spawn(move || crate::console(&s, &line));
        return true;
    }
    let mut ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get_mut(&p) else { return false };
    pl.pending.push(Pending::Command(line));
    true
}

/// ABI 5: временный скин игрока (пусто — вернуть свой).
extern "C" fn h_set_skin(c: *mut c_void, p: i32, d: *const u8, n: usize) -> bool {
    unsafe { &*(c as *const Ctx) }.skins.store(true, std::sync::atomic::Ordering::Relaxed);
    let data = if d.is_null() || n == 0 { &[][..] } else { unsafe { std::slice::from_raw_parts(d, n) } };
    crate::skin_override(sh(), p, data)
}

/// ABI 5: ник над головой виден или скрыт у всех.
extern "C" fn h_set_nametag(c: *mut c_void, p: i32, visible: bool) -> bool {
    unsafe { &*(c as *const Ctx) }.skins.store(true, std::sync::atomic::Ordering::Relaxed);
    crate::nametag(sh(), p, visible)
}

extern "C" fn h_claim_hits(c: *mut c_void, on: bool) {
    let id = ctx_id(c);
    let mut cl = CLAIM.lock().unwrap();
    if on {
        *cl = Some(id);
    } else if cl.as_ref() == Some(&id) {
        *cl = None;
    }
}

extern "C" fn h_report_hit(_c: *mut c_void, p: i32, h: *const Hit) -> bool {
    if h.is_null() || CLAIM.lock().unwrap().is_none() {
        return false;
    }
    let mut q = HITS.lock().unwrap();
    if q.len() < 2000 {
        q.push((p, unsafe { *h }));
    }
    true
}

/// ABI 10: закреплённые предметы хотбара игрока (locks.rs); `[]` — снять. false — нет игрока или описание плохое.
extern "C" fn h_lock_items(c: *mut c_void, p: i32, spec: Str) -> bool {
    let l = match crate::locks::parse(unsafe { spec.as_str() }) {
        Ok(l) => Arc::new(l),
        Err(e) => {
            println!("[{}] закреплённые предметы: {e}", ctx_id(c));
            return false;
        }
    };
    unsafe { &*(c as *const Ctx) }.locks.store(true, std::sync::atomic::Ordering::Relaxed);
    let mut ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get_mut(&p) else { return false };
    pl.locks = l.clone();
    pl.pending.push(Pending::Locks(l));
    true
}

/// ABI 10: какой из закреплённых лежит в ячейке окна — номер в описании lock_items; −1 — обычный предмет или пусто.
extern "C" fn h_locked_at(_c: *mut c_void, p: i32, slot: i32) -> i32 {
    let ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get(&p) else { return -1 };
    let Some(it) = usize::try_from(slot).ok().and_then(|s| pl.inv.s.get(s).copied().flatten()) else { return -1 };
    pl.locks.iter().position(|l| l.item.3 == it.3).map_or(-1, |i| i as i32)
}

/// ABI 8: голова с картинкой в инвентарь (место проверяем по инвентарю с учётом уже отложенного).
extern "C" fn h_give_head(_c: *mut c_void, p: i32, hash: Str, name: Str, count: u8) -> bool {
    let (hash, name) = unsafe { (hash.as_str().to_ascii_lowercase(), name.as_str().to_string()) };
    if !crate::heads::valid_hash(&hash) || count == 0 {
        return false;
    }
    let it = (crate::heads::ITEM, count.min(64), crate::heads::PLAYER, crate::heads::learn(&hash, &name));
    let mut ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get_mut(&p) else { return false };
    let mut inv = pl.inv.clone();
    for op in &pl.pending {
        match op {
            Pending::Slot(s, _, v) => inv.s[*s] = *v,
            Pending::Give(g) => {
                inv.add(*g);
            }
            _ => {}
        }
    }
    if inv.add(it) > 0 {
        return false;
    }
    pl.pending.push(Pending::Give(it));
    true
}

extern "C" fn h_player_op(_c: *mut c_void, p: i32, op: u32, a: f64, b: f64, c: f64) -> bool {
    use crate::admin::Op;
    if ![a, b, c].iter().all(|v| v.is_finite()) {
        return false;
    }
    let mut ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get_mut(&p) else { return false };
    let op = match op {
        0 => Op::Heal(a.max(0.0) as f32),
        1 => Op::Clear,
        2 if (0.0..=3.0).contains(&a) => Op::Gm(a as u8),
        3 => Op::Tp(pl.wid, a, b, c),
        // 3 и номер мира + 1 старшими битами — в точку другого мира (Server::move_to_world)
        _ if op & 0xFF == 3 && crate::world::world_kind((op >> 8) as usize - 1) != crate::world::WorldKind::Off => Op::Tp((op >> 8) as usize - 1, a, b, c),
        4 => {
            pl.immortal = a != 0.0;
            return true;
        }
        _ => return false,
    };
    drop(ps);
    crate::admin::push(p, Op::Quiet(Box::new(op)));
    true
}

extern "C" fn h_set_hitbox(c: *mut c_void, p: i32, d: *const f64, n: usize) -> bool {
    let v: Vec<[f64; 6]> = if d.is_null() || n == 0 { Vec::new() } else { unsafe { std::slice::from_raw_parts(d as *const [f64; 6], n.min(64)) }.to_vec() };
    if v.iter().flatten().any(|x| !x.is_finite()) {
        return false;
    }
    unsafe { &*(c as *const Ctx) }.skins.store(true, std::sync::atomic::Ordering::Relaxed); // вернуть при выгрузке
    let mut ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get_mut(&p) else { return false };
    pl.hitbox = v;
    true
}

extern "C" fn h_log(c: *mut c_void, s: Str) {
    println!("[{}] {}", ctx_id(c), unsafe { s.as_str() });
}

extern "C" fn h_broadcast(_c: *mut c_void, s: Str) {
    sh().broadcast_chat(unsafe { s.as_str() });
}

/// Отправитель «консоль» у команд модулей (console → modules::command): ник CONSOLE, все права, ответы — в журнал.
pub const CONSOLE: i32 = -1;

extern "C" fn h_send_message(_c: *mut c_void, p: i32, s: Str) -> bool {
    if p == CONSOLE {
        println!("{}", crate::strip_colors(unsafe { s.as_str() }));
        return true;
    }
    let ps = sh().players.lock().unwrap();
    match ps.get(&p) {
        Some(pl) => {
            crate::send(&pl.tx, crate::chat_packet(&crate::chat_json(unsafe { s.as_str() }), 0));
            true
        }
        None => false,
    }
}

/// ABI 11: «хэш\nназвание» головы с картинкой в ячейке инвентаря.
extern "C" fn h_head_at(c: *mut c_void, p: i32, slot: i32, buf: *mut u8, cap: usize) -> usize {
    let mut it = Item::EMPTY;
    if !h_get_slot(c, p, slot, &mut it) || it.id != crate::heads::ITEM || it.damage != crate::heads::PLAYER {
        return 0;
    }
    let x = sh().players.lock().unwrap().get(&p).map_or(0, |pl| pl.inv.s[slot as usize].map_or(0, |i| i.3));
    let Some((h, n)) = crate::heads::get(x) else { return 0 };
    let s = format!("{h}\n{n}");
    if s.len() > cap {
        return 0;
    }
    unsafe { std::ptr::copy_nonoverlapping(s.as_ptr(), buf, s.len()) };
    s.len()
}

/// ABI 12: права и вид ников от модуля ролей.
extern "C" fn h_roles_set(c: *mut c_void, json: Str) -> bool {
    let t = unsafe { json.as_str() };
    let v = if t.is_empty() { None } else {
        match serde_json::from_str::<serde_json::Value>(t) {
            Ok(v) => Some(v),
            Err(e) => {
                println!("[{}] roles_set: {e}", ctx_id(c));
                return false;
            }
        }
    };
    unsafe { &*(c as *const Ctx) }.roles.store(v.is_some(), std::sync::atomic::Ordering::Relaxed);
    sh().perms.lock().unwrap().set_roles(v.as_ref());
    crate::restyle(sh());
    true
}

extern "C" fn h_roles_info(_c: *mut c_void, buf: *mut u8, cap: usize) -> usize {
    let mut v = sh().perms.lock().unwrap().info();
    // список модулей сейчас меняется — обойтись без команд, а не ждать под чужим замком
    v["commands"] = MODS.try_read().map(|m| m.iter().flat_map(|m| m.ctx.commands.lock().unwrap().clone()).collect::<Vec<_>>()).unwrap_or_default().into_iter().map(|(a, b)| serde_json::json!([a, b])).collect();
    v["server"] = crate::bridge::server_id().unwrap_or_default().into();
    let s = v.to_string();
    if s.len() <= cap {
        unsafe { std::ptr::copy_nonoverlapping(s.as_ptr(), buf, s.len()) };
    }
    s.len()
}

extern "C" fn h_zone_set(c: *mut c_void, p: i32, json: Str) -> bool {
    let t = unsafe { json.as_str() };
    let z = if t.is_empty() {
        Default::default()
    } else {
        match serde_json::from_str::<serde_json::Value>(t) {
            Ok(v) => crate::zone::Zone::parse(&v),
            Err(e) => {
                println!("[{}] zone_set: {e}", ctx_id(c));
                return false;
            }
        }
    };
    unsafe { &*(c as *const Ctx) }.zones.store(true, std::sync::atomic::Ordering::Relaxed);
    let mut ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get_mut(&p) else { return false };
    if *pl.zone_fx != z {
        pl.zone_fx = Arc::new(z);
        pl.pending.push(Pending::Zone(pl.zone_fx.clone()));
    }
    true
}

extern "C" fn h_zone_bits(_c: *mut c_void, p: i32) -> u64 {
    sh().players.lock().unwrap().get(&p).map_or(0, |p| p.zone_fx.bits)
}

extern "C" fn h_selection(_c: *mut c_void, p: i32, out: *mut i32) -> bool {
    let Some([Some(a), Some(b)]) = sh().players.lock().unwrap().get(&p).map(|p| p.sel) else { return false };
    for (i, v) in a.into_iter().chain(b).enumerate() {
        unsafe { *out.add(i) = v };
    }
    true
}

extern "C" fn h_title(_c: *mut c_void, p: i32, title: Str, sub: Str, stay: i32) -> bool {
    use crate::{chat_json, proto::Buf, send};
    let (t, u) = unsafe { (title.as_str(), sub.as_str()) };
    let ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get(&p) else { return false };
    send(&pl.tx, Buf::packet(0x45).varint(2).i32(10).i32(stay.clamp(1, 1200)).i32(10).take());
    send(&pl.tx, Buf::packet(0x45).varint(1).string(&chat_json(u)).take());
    send(&pl.tx, Buf::packet(0x45).varint(0).string(&chat_json(t)).take());
    true
}

extern "C" fn h_selection_set(_c: *mut c_void, p: i32, a: *const i32, b: *const i32) -> bool {
    let one = |v: *const i32| (!v.is_null()).then(|| unsafe { *(v as *const [i32; 3]) });
    let (a, b) = (one(a), one(b));
    let mut ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get_mut(&p) else { return false };
    pl.sel = [a.or(pl.sel[0]), b.or(pl.sel[1])]; // сразу: модуль может тут же спросить
    pl.pending.push(Pending::Select(a, b));
    true
}

extern "C" fn h_player_name(_c: *mut c_void, p: i32, buf: *mut u8, cap: usize) -> usize {
    let ps = sh().players.lock().unwrap();
    let name = if p == CONSOLE { "CONSOLE".to_string() } else {
        let Some(pl) = ps.get(&p) else { return 0 };
        pl.name.clone()
    };
    let b = name.as_bytes();
    let n = b.len().min(cap);
    unsafe { std::ptr::copy_nonoverlapping(b.as_ptr(), buf, n) };
    n
}

extern "C" fn h_player_pos(_c: *mut c_void, p: i32, out: *mut Pos) -> bool {
    let ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get(&p) else { return false };
    unsafe { *out = Pos { world: pl.wid as u32, x: pl.x, y: pl.y, z: pl.z, yaw: pl.yaw, pitch: pl.pitch } };
    true
}

extern "C" fn h_players(_c: *mut c_void, out: *mut i32, cap: usize) -> usize {
    let ps = sh().players.lock().unwrap();
    for (i, id) in ps.keys().take(cap).enumerate() {
        unsafe { *out.add(i) = *id };
    }
    ps.len()
}

extern "C" fn h_find_player(_c: *mut c_void, name: Str) -> i32 {
    let n = unsafe { name.as_str() };
    sh().players.lock().unwrap().iter().find(|(_, p)| p.name.eq_ignore_ascii_case(n)).map(|(id, _)| *id).unwrap_or(-1)
}

fn world(w: u32) -> Option<&'static Mutex<World>> {
    sh().worlds.get(w as usize)
}

extern "C" fn h_get_block(_c: *mut c_void, w: u32, x: i32, y: i32, z: i32) -> u32 {
    world(w).map(|m| m.lock().unwrap().get(x, y, z) as u32).unwrap_or(0)
}

extern "C" fn h_set_block(_c: *mut c_void, w: u32, x: i32, y: i32, z: i32, b: u32) -> bool {
    if world(w).is_none() || !(crate::MIN_Y..=crate::MAX_Y).contains(&y) {
        return false;
    }
    crate::apply_block(sh(), w as usize, x, y, z, b as u16, None).is_some()
}

extern "C" fn h_register_command(c: *mut c_void, name: Str, help: Str) {
    let ctx = unsafe { &*(c as *const Ctx) };
    let (n, h) = unsafe { (name.as_str().trim_start_matches('/').to_string(), help.as_str().to_string()) };
    let mut cs = ctx.commands.lock().unwrap();
    if !cs.iter().any(|x| x.0 == n) {
        cs.push((n, h));
    }
}

// ---------- ABI 2 ----------

extern "C" fn h_player_info(_c: *mut c_void, p: i32, out: *mut PlayerInfo) -> bool {
    let ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get(&p) else { return false };
    unsafe {
        *out = PlayerInfo { gamemode: pl.gamemode, sneaking: pl.sneaking, held: pl.held as u8, health: pl.health, max_health: pl.skills.max_health() }
    };
    true
}

extern "C" fn h_has_perm(_c: *mut c_void, p: i32, perm: Str) -> bool {
    if p == CONSOLE {
        return true;
    }
    let Some(name) = sh().players.lock().unwrap().get(&p).map(|pl| pl.name.clone()) else { return false };
    sh().perms.lock().unwrap().has(&name, unsafe { perm.as_str() })
}

extern "C" fn h_action_bar(_c: *mut c_void, p: i32, s: Str) -> bool {
    let ps = sh().players.lock().unwrap();
    match ps.get(&p) {
        Some(pl) => {
            crate::send(&pl.tx, crate::chat_packet(&crate::chat_json(unsafe { s.as_str() }), 2));
            true
        }
        None => false,
    }
}

extern "C" fn h_get_slot(_c: *mut c_void, p: i32, slot: i32, out: *mut Item) -> bool {
    if !(0..crate::inventory::SLOTS as i32).contains(&slot) {
        return false;
    }
    let ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get(&p) else { return false };
    // запись модуля, которую соединение ещё не забрало, важнее копии инвентаря
    let mut it = pl.inv.s[slot as usize];
    for op in &pl.pending {
        if let Pending::Slot(s, expect, v) = op {
            if *s == slot as usize && (*expect == i32::MIN || slot_id(it) == *expect) {
                it = *v;
            }
        }
    }
    unsafe { *out = it.map_or(Item::EMPTY, |i| Item::new(i.0, i.1, i.2)) };
    true
}

extern "C" fn h_set_slot(_c: *mut c_void, p: i32, slot: i32, expect: i32, item: Item) -> bool {
    if !(0..crate::inventory::SLOTS as i32).contains(&slot) {
        return false;
    }
    let mut ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get_mut(&p) else { return false };
    let mut cur = pl.inv.s[slot as usize];
    for op in &pl.pending {
        if let Pending::Slot(s, e, v) = op {
            if *s == slot as usize && (*e == i32::MIN || slot_id(cur) == *e) {
                cur = *v;
            }
        }
    }
    if expect != i32::MIN && slot_id(cur) != expect {
        return false;
    }
    // x (редкость/свойства своих предметов) сохраняем, если id тот же
    let x = cur.filter(|c| c.0 == item.id).map_or(0, |c| c.3);
    let it = (!item.is_empty()).then_some((item.id, item.count, item.damage, x));
    // ожидаем то, что видели сами (с учётом очереди): соединение проверит ещё раз по своему инвентарю
    pl.pending.push(Pending::Slot(slot as usize, if expect == i32::MIN { i32::MIN } else { slot_id(cur) }, it));
    true
}

extern "C" fn h_damage_player(_c: *mut c_void, p: i32, amount: f32, why: Str) -> bool {
    if !amount.is_finite() || amount <= 0.0 {
        return false;
    }
    let mut ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get_mut(&p) else { return false };
    let why = unsafe { why.as_str() };
    pl.pending.push(Pending::Damage(amount.min(1000.0), if why.is_empty() { "погиб".into() } else { why.chars().take(100).collect() }));
    true
}

#[allow(clippy::too_many_arguments)]
extern "C" fn h_play_sound(_c: *mut c_void, w: u32, x: f64, y: f64, z: f64, name: Str, volume: f32, pitch: f32, range: f64) {
    let name = unsafe { name.as_str() };
    if name.is_empty() || name.len() > 64 || ![x, y, z, range].iter().all(|v| v.is_finite()) {
        return;
    }
    let pitch = (pitch.clamp(0.5, 2.0) * 63.0).round() as u8;
    let ps = sh().players.lock().unwrap();
    for pl in ps.values().filter(|pl| pl.wid == w as usize) {
        // замкнутый мир планеты: расстояние кратчайшее, звук — в ближайшем образе (docs/PLANETS-V3.md B.2)
        let f = pl.view(x, z);
        let (dx, dy, dz) = (pl.x - f.x(x), pl.y - y, pl.z - f.z(z));
        if dx * dx + dy * dy + dz * dz > range * range {
            continue;
        }
        let pk = crate::proto::Buf::packet(0x29)
            .string(name)
            .i32((f.x(x) * 8.0) as i32)
            .i32((f.y(y) * 8.0) as i32)
            .i32((f.z(z) * 8.0) as i32)
            .f32(volume.max(0.0))
            .u8(pitch)
            .take();
        crate::send(&pl.tx, pk);
    }
}

// ---------- ABI 3 ----------

extern "C" fn h_send_plugin(c: *mut c_void, p: i32, ch: Str, d: *const u8, n: usize) -> bool {
    let ch = unsafe { ch.as_str() };
    if ch.is_empty() || ch.chars().count() > 20 || n > 32767 || (d.is_null() && n > 0) {
        return false;
    }
    let data = if n == 0 { &[][..] } else { unsafe { std::slice::from_raw_parts(d, n) } };
    let mut ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get_mut(&p) else { return false };
    if ch == "MC189|HoBuild" {
        if c.is_null() || data.len() != 1 || data[0] > 1 { return false; }
        let ctx = unsafe { &*(c as *const Ctx) };
        if !ctx.id.lock().map_or(false, |id| id.as_str() == "hobuild") { return false; }
        pl.hobuild = data[0] == 1 && pl.gamemode == 1;
    }
    crate::send(&pl.tx, crate::proto::Buf::packet(0x3F).string(ch).bytes(data).take());
    true
}

#[allow(clippy::too_many_arguments)]
extern "C" fn h_play_sound_to(_c: *mut c_void, p: i32, x: f64, y: f64, z: f64, name: Str, volume: f32, pitch: f32) -> bool {
    let name = unsafe { name.as_str() };
    if name.is_empty() || name.len() > 64 || ![x, y, z].iter().all(|v| v.is_finite()) || !volume.is_finite() {
        return false;
    }
    let pitch = (pitch.clamp(0.5, 2.0) * 63.0).round() as u8;
    let ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get(&p) else { return false };
    let f = pl.view(x, z);
    let pk = crate::proto::Buf::packet(0x29)
        .string(name)
        .i32((f.x(x) * 8.0) as i32)
        .i32((f.y(y) * 8.0) as i32)
        .i32((f.z(z) * 8.0) as i32)
        .f32(volume.max(0.0))
        .u8(pitch)
        .take();
    crate::send(&pl.tx, pk);
    true
}

extern "C" fn h_client_y_base(_c: *mut c_void, p: i32, out: *mut i32) -> bool {
    let ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get(&p) else { return false };
    unsafe { *out = pl.wy };
    true
}

/// Пуля проходит сквозь блок: воздух, жидкости, растения, факелы, рельсы, таблички, кнопки и т.п.
pub fn bullet_passes(b: u16) -> bool {
    let id = b >> 4;
    if matches!(
        id,
        0 | 6 | 8..=11 | 27 | 28 | 30..=32 | 37..=40 | 50 | 51 | 55 | 59 | 63 | 65 | 66 | 68..=70 | 72 | 75..=77 | 83 | 90 | 93 | 94
            | 104 | 105 | 106 | 111 | 115 | 119 | 131 | 132 | 141..=143 | 147..=150 | 157 | 171 | 175
    ) {
        return true;
    }
    use crate::blocks::Kind;
    matches!(crate::blocks::get(id).map(|d| d.kind), Some(Kind::Plant | Kind::Flat | Kind::Torch | Kind::Button))
}

/// Коробки столкновений блока для предметов на земле (в клетке).
pub fn block_boxes(b: u16, at: impl Fn(i32, i32, i32) -> u16, mut push: impl FnMut([f64; 6])) {
    // сквозь листву и стекло пуля может пройти, а предмет — нет: проходимо только то, у чего нет тела
    if bullet_passes(b) && !matches!(b >> 4, 111 | 171) {
        return;
    }
    match shapes(b, at) {
        Some(v) => v.into_iter().for_each(push),
        None => push([0.0, 0.0, 0.0, 1.0, 1.0, 1.0]),
    }
}

/// Форма неполного блока для пуль — коробки [x0, y0, z0, x1, y1, z1] в клетке; None — целый куб. at — сосед.
fn shapes(b: u16, at: impl Fn(i32, i32, i32) -> u16) -> Option<Vec<[f64; 6]>> {
    const T: f64 = 0.1875;
    let (id, m) = (b >> 4, b & 15);
    let slab = |top: bool| if top { [0.0, 0.5, 0.0, 1.0, 1.0, 1.0] } else { [0.0, 0.0, 0.0, 1.0, 0.5, 1.0] };
    // плита толщиной T у стороны: 0 — запад (x=0), 1 — север (z=0), 2 — восток, 3 — юг
    let side = |s: u16| match s & 3 {
        0 => [0.0, 0.0, 0.0, T, 1.0, 1.0],
        1 => [0.0, 0.0, 0.0, 1.0, 1.0, T],
        2 => [1.0 - T, 0.0, 0.0, 1.0, 1.0, 1.0],
        _ => [0.0, 0.0, 1.0 - T, 1.0, 1.0, 1.0],
    };
    let fence = |id: u16| matches!(id, 85 | 113 | 188..=192);
    let gate = |id: u16| matches!(id, 107 | 183..=187);
    let pane = |id: u16| matches!(id, 101 | 102 | 160);
    // столб и перекладины к соседям; r — полтолщины
    let post = |r: f64, joins: &dyn Fn(u16) -> bool, alone: bool| {
        let full = |n: u16| n >> 4 != 0 && !bullet_passes(n) && shapes_full(n);
        let j = |dx, dz| {
            let n = at(dx, 0, dz);
            joins(n >> 4) || full(n)
        };
        let (a, c) = (0.5 - r, 0.5 + r);
        let mut v = vec![[a, 0.0, a, c, 1.0, c]];
        let (w, e, n, s) = (j(-1, 0), j(1, 0), j(0, -1), j(0, 1));
        let all = alone && !w && !e && !n && !s; // стекло без соседей — крест
        if w || all {
            v.push([0.0, 0.0, a, c, 1.0, c]);
        }
        if e || all {
            v.push([a, 0.0, a, 1.0, 1.0, c]);
        }
        if n || all {
            v.push([a, 0.0, 0.0, c, 1.0, c]);
        }
        if s || all {
            v.push([a, 0.0, a, c, 1.0, 1.0]);
        }
        v
    };
    Some(match id {
        44 | 126 | 182 => vec![slab(m & 8 != 0)],
        x if pane(x) => post(0.0625, &pane, true),
        x if fence(x) => post(0.125, &|n| fence(n) || gate(n), false),
        139 => post(0.25, &|n| n == 139 || gate(n), false),
        x if gate(x) => match m {
            m if m & 4 != 0 => vec![],
            m if m & 1 == 0 => vec![[0.0, 0.0, 0.375, 1.0, 1.0, 0.625]],
            _ => vec![[0.375, 0.0, 0.0, 0.625, 1.0, 1.0]],
        },
        118 => vec![[0.0, 0.0, 0.0, 1.0, 0.3125, 1.0], [0.0, 0.0, 0.0, 0.125, 1.0, 1.0], [0.875, 0.0, 0.0, 1.0, 1.0, 1.0], [0.0, 0.0, 0.0, 1.0, 1.0, 0.125], [0.0, 0.0, 0.875, 1.0, 1.0, 1.0]],
        // ступени: половина снизу (сверху) и половина клетки с той стороны, куда подъём
        53 | 67 | 108 | 109 | 114 | 128 | 134..=136 | 156 | 163 | 164 | 180 => vec![
            slab(m & 4 != 0),
            match m & 3 {
                0 => [0.5, 0.0, 0.0, 1.0, 1.0, 1.0],
                1 => [0.0, 0.0, 0.0, 0.5, 1.0, 1.0],
                2 => [0.0, 0.0, 0.5, 1.0, 1.0, 1.0],
                _ => [0.0, 0.0, 0.0, 1.0, 1.0, 0.5],
            },
        ],
        // дверь: направление и «открыта» — в нижней половине, петли — в верхней
        64 | 71 | 193..=197 => {
            let (low, up) = if m & 8 != 0 { (at(0, -1, 0) & 15, m) } else { (m, at(0, 1, 0) & 15) };
            let dir = low & 3;
            let s = if low & 4 == 0 { dir } else if up & 1 == 0 { dir + 1 } else { dir + 3 };
            vec![side(s)]
        }
        // люк
        96 | 167 => vec![if m & 4 != 0 {
            side([3, 1, 2, 0][(m & 3) as usize])
        } else if m & 8 != 0 {
            [0.0, 1.0 - T, 0.0, 1.0, 1.0, 1.0]
        } else {
            [0.0, 0.0, 0.0, 1.0, T, 1.0]
        }],
        26 => vec![[0.0, 0.0, 0.0, 1.0, 0.5625, 1.0]],
        54 | 130 | 146 => vec![[0.0625, 0.0, 0.0625, 0.9375, 0.875, 0.9375]],
        60 => vec![[0.0, 0.0, 0.0, 1.0, 0.9375, 1.0]],
        78 => vec![[0.0, 0.0, 0.0, 1.0, ((m & 7) + 1) as f64 / 8.0, 1.0]],
        _ => return None,
    })
}

/// Целый ли куб (к нему тянутся заборы и стёкла).
fn shapes_full(b: u16) -> bool {
    !matches!(b >> 4, 26 | 44 | 53 | 54 | 60 | 64 | 67 | 71 | 78 | 85 | 96 | 101 | 102 | 107..=109 | 113 | 114 | 118 | 126 | 128 | 130 | 134..=136 | 139 | 146 | 156 | 160 | 163 | 164 | 167 | 180 | 182..=197)
}

/// Пересечение луча o + t·d (t ≥ 0) с коробкой: вход t или None.
fn ray_box(o: [f64; 3], d: [f64; 3], lo: [f64; 3], hi: [f64; 3]) -> Option<f64> {
    let (mut t0, mut t1) = (0.0f64, f64::INFINITY);
    for a in 0..3 {
        if d[a].abs() < 1e-12 {
            if o[a] < lo[a] || o[a] > hi[a] {
                return None;
            }
        } else {
            let (mut n, mut f) = ((lo[a] - o[a]) / d[a], (hi[a] - o[a]) / d[a]);
            if n > f {
                std::mem::swap(&mut n, &mut f);
            }
            t0 = t0.max(n);
            t1 = t1.min(f);
            if t0 > t1 {
                return None;
            }
        }
    }
    Some(t0)
}

/// Луч по блокам и игрокам мира w (см. Host::raycast).
pub fn raycast(sh: &Shared, w: usize, o: [f64; 3], d: [f64; 3], max: f64, except: i32) -> Hit {
    let mut hit = Hit::default();
    let len = (d[0] * d[0] + d[1] * d[1] + d[2] * d[2]).sqrt();
    if sh.worlds.get(w).is_none() || !len.is_finite() || len < 1e-9 || !o.iter().all(|v| v.is_finite()) || !max.is_finite() {
        return hit;
    }
    let d = [d[0] / len, d[1] / len, d[2] / len];
    let max = max.clamp(0.0, 1024.0);
    // игроки: коробка 0.6 × 1.8 (присел — 1.5), голова — верхние 0.45
    let mut best = max;
    {
        let ps = sh.players.lock().unwrap();
        for (id, p) in ps.iter() {
            if *id == except || p.wid != w || p.gamemode == 3 || p.health <= 0.0 {
                continue;
            }
            let h = if p.sneaking { 1.5 } else { 1.8 };
            // замкнутый мир планеты: игрок — в образе, ближайшем к началу луча (луч через шов)
            let (px, pz) = (crate::wrap::near(w, o[0], p.x), crate::wrap::near(w, o[2], p.z));
            // своя рамка (модуль, ABI 6): маленький прячущийся «Хамелеона» в позе
            let own = p.hitbox.iter().filter_map(|b| ray_box(o, d, [px + b[0], p.y + b[1], pz + b[2]], [px + b[3], p.y + b[4], pz + b[5]])).fold(None, |m: Option<f64>, t| Some(m.map_or(t, |m| m.min(t))));
            if !p.hitbox.is_empty() {
                if let Some(t) = own.filter(|t| *t <= best) {
                    best = t;
                    hit = Hit { kind: Hit::PLAYER, player: *id, x: o[0] + d[0] * t, y: o[1] + d[1] * t, z: o[2] + d[2] * t, dist: t, ..Hit::default() };
                }
                continue;
            }
            if let Some(t) = ray_box(o, d, [px - 0.3, p.y, pz - 0.3], [px + 0.3, p.y + h, pz + 0.3]) {
                if t <= best {
                    best = t;
                    let hy = o[1] + d[1] * t;
                    hit = Hit { kind: Hit::PLAYER, player: *id, head: hy >= p.y + h - 0.45, x: o[0] + d[0] * t, y: hy, z: o[2] + d[2] * t, dist: t, ..Hit::default() };
                }
            }
        }
    }
    // блоки: обход клеток (Amanatides–Woo) до ближайшего игрока
    let world = sh.worlds[w].lock().unwrap();
    let mut c = [o[0].floor() as i64, o[1].floor() as i64, o[2].floor() as i64];
    let mut step = [0i64; 3];
    let mut tmax = [f64::INFINITY; 3];
    let mut tdelta = [f64::INFINITY; 3];
    for a in 0..3 {
        if d[a] > 0.0 {
            step[a] = 1;
            tmax[a] = ((c[a] + 1) as f64 - o[a]) / d[a];
            tdelta[a] = 1.0 / d[a];
        } else if d[a] < 0.0 {
            step[a] = -1;
            tmax[a] = (c[a] as f64 - o[a]) / d[a];
            tdelta[a] = -1.0 / d[a];
        }
    }
    let mut t = 0.0;
    while t <= best {
        let (x, y, z) = (c[0] as i32, c[1] as i32, c[2] as i32);
        if (crate::MIN_Y..=crate::MAX_Y).contains(&y) {
            let b = world.get(x, y, z);
            let solid = if bullet_passes(b) {
                false
            } else if let Some(bs) = shapes(b, |dx, dy, dz| world.get(x + dx, y + dy, z + dz)) {
                // полублок, забор, стекло…: пуля задевает только то, что в клетке на самом деле есть
                let (x, y, z) = (x as f64, y as f64, z as f64);
                let near = bs.iter().filter_map(|s| ray_box(o, d, [x + s[0], y + s[1], z + s[2]], [x + s[3], y + s[4], z + s[5]])).fold(f64::INFINITY, f64::min);
                if near <= best {
                    t = t.max(near);
                    true
                } else {
                    false
                }
            } else {
                true
            };
            if solid {
                return Hit { kind: Hit::BLOCK, x: o[0] + d[0] * t, y: o[1] + d[1] * t, z: o[2] + d[2] * t, dist: t, bx: x, by: y, bz: z, block: b as u32, ..Hit::default() };
            }
        }
        let a = if tmax[0] < tmax[1] { if tmax[0] < tmax[2] { 0 } else { 2 } } else if tmax[1] < tmax[2] { 1 } else { 2 };
        t = tmax[a];
        tmax[a] += tdelta[a];
        c[a] += step[a];
    }
    hit
}

#[allow(clippy::too_many_arguments)]
extern "C" fn h_raycast(_c: *mut c_void, w: u32, x: f64, y: f64, z: f64, dx: f64, dy: f64, dz: f64, max: f64, except: i32, out: *mut Hit) -> u32 {
    let h = raycast(sh(), w as usize, [x, y, z], [dx, dy, dz], max, except);
    unsafe { *out = h };
    h.kind
}

#[cfg(test)]
mod shape_tests {
    use super::*;

    /// Задевает ли луч блок b (в клетке 0,0,0) раньше, чем уйдёт из клетки.
    fn hits(b: u16, o: [f64; 3], d: [f64; 3], at: impl Fn(i32, i32, i32) -> u16) -> bool {
        match shapes(b, at) {
            None => true,
            Some(v) => v.iter().any(|s| ray_box(o, d, [s[0], s[1], s[2]], [s[3], s[4], s[5]]).is_some()),
        }
    }

    #[test]
    fn bullets_see_real_shapes() {
        let air = |_: i32, _: i32, _: i32| 0u16;
        let east = [1.0, 0.0, 0.0];
        // над нижним полублоком пуля летит, в сам — нет; верхний — наоборот
        assert!(!hits(44 << 4, [-1.0, 0.7, 0.5], east, air) && hits(44 << 4, [-1.0, 0.3, 0.5], east, air));
        assert!(hits(44 << 4 | 8, [-1.0, 0.7, 0.5], east, air) && !hits(44 << 4 | 8, [-1.0, 0.3, 0.5], east, air));
        // забор: мимо столба — пролетает; с соседом на востоке и западе — перекладины
        assert!(!hits(85 << 4, [0.5, 0.5, -1.0], [0.2, 0.0, 1.0], air) || hits(85 << 4, [0.5, 0.5, -1.0], [0.0, 0.0, 1.0], air));
        assert!(!hits(85 << 4, [0.1, 0.5, -1.0], [0.0, 0.0, 1.0], air));
        assert!(hits(85 << 4, [0.1, 0.5, -1.0], [0.0, 0.0, 1.0], |x, _, _| if x < 0 { 85 << 4 } else { 0 }));
        // окно между двумя стенами — не насквозь
        let wall = |x: i32, _: i32, _: i32| if x != 0 { 1 << 4 } else { 0 };
        assert!(hits(102 << 4, [0.2, 0.5, -1.0], [0.0, 0.0, 1.0], wall) && !hits(102 << 4, [0.1, 0.5, 0.2], [1.0, 0.0, 0.1], wall));
        // котёл: в середину сверху — дно, сбоку — стенка
        assert!(hits(118 << 4, [-1.0, 0.8, 0.5], east, air));
        // камень — целый
        assert!(hits(1 << 4, [-1.0, 0.9, 0.9], east, air));
    }
}
