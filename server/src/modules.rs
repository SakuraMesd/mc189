//! Модули сервера: динамические библиотеки из папки module/ (как плагины), C-интерфейс — крейт mc189-module-api.
//! Файл копируется в module/.loaded/<имя>-N.<расш> и грузится оттуда — оригинал можно заменять на живом сервере,
//! потом `module reload` в консоли. Список и вызовы — под RwLock: обработчики идут параллельно, перезагрузка ждёт их.

use crate::{Shared, World};
use mc189_module_api::{Host, ModuleVTable, Pos, Str, ABI, ENTRY};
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
}

struct Loaded {
    id: String,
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
    if vt.abi != ABI {
        return Err(format!("версия API {} (сервер — {ABI}): пересоберите модуль", vt.abi));
    }
    let id = unsafe { vt.id.as_str() }.to_string();
    let version = unsafe { vt.version.as_str() }.to_string();
    if MODS.read().unwrap().iter().any(|m| m.id == id) {
        (vt.drop)(vt.state);
        return Err(format!("модуль {id} уже загружен"));
    }
    let mut ctx = Box::new(Ctx { id: Mutex::new(id.clone()), commands: Mutex::new(Vec::new()) });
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
    });
    (vt.enable)(vt.state, &*host);
    println!("[модули] {id} {version} ← {}", file.display());
    MODS.write().unwrap().push(Loaded { id: id.clone(), version, file: file.to_path_buf(), vt, ctx, host, _lib: lib });
    Ok(id)
}

fn unload_one(m: Loaded) {
    (m.vt.disable)(m.vt.state);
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
                let (out, keep): (Vec<_>, Vec<_>) = all.into_iter().partition(|m| target.as_ref().map_or(true, |t| &m.id == t));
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

// ---------- функции сервера для модулей ----------

fn sh() -> &'static Arc<Shared> {
    SH.get().expect("modules::init")
}

fn ctx_id(c: *mut c_void) -> String {
    unsafe { &*(c as *const Ctx) }.id.lock().unwrap().clone()
}

extern "C" fn h_log(c: *mut c_void, s: Str) {
    println!("[{}] {}", ctx_id(c), unsafe { s.as_str() });
}

extern "C" fn h_broadcast(_c: *mut c_void, s: Str) {
    sh().broadcast_chat(unsafe { s.as_str() });
}

extern "C" fn h_send_message(_c: *mut c_void, p: i32, s: Str) -> bool {
    let ps = sh().players.lock().unwrap();
    match ps.get(&p) {
        Some(pl) => {
            crate::send(&pl.tx, crate::chat_packet(&crate::chat_json(unsafe { s.as_str() }), 0));
            true
        }
        None => false,
    }
}

extern "C" fn h_player_name(_c: *mut c_void, p: i32, buf: *mut u8, cap: usize) -> usize {
    let ps = sh().players.lock().unwrap();
    let Some(pl) = ps.get(&p) else { return 0 };
    let b = pl.name.as_bytes();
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
