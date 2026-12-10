//! Cadance.exe для игроков — один файл. Tauri на нашей сборке (MinGW) не может вшить WebView2Loader.dll в exe,
//! поэтому лаунчер (CadanceApp.exe + dll) лежит здесь сжатым: при запуске распаковывается в
//! %LOCALAPPDATA%\Cadance\app\<хэш> (один раз на версию), старые версии удаляются, и запускается с теми же аргументами.
//! Путь к этому exe передаётся в CADANCE_EXE (server.txt рядом с ним по-прежнему работает).
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]
use std::io::Read;
use std::path::{Path, PathBuf};

static APP: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/app.z"));
static WV2: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/wv2.z"));
const HASH: &str = env!("CADANCE_HASH");
/// Номер выпуска вшитого лаунчера (CADANCE_BUILD при сборке; своя сборка — 0).
const BUILD: &str = env!("CADANCE_BUILD");

fn unpack(z: &[u8], to: &Path) -> std::io::Result<()> {
    let mut data = Vec::new();
    flate2::read::ZlibDecoder::new(z).read_to_end(&mut data)?;
    // во временный файл и переименование: оборванная распаковка не оставит битый exe
    let tmp = to.with_extension(format!("part{}", std::process::id()));
    std::fs::write(&tmp, &data)?;
    match std::fs::rename(&tmp, to) {
        Ok(()) => Ok(()),
        Err(e) => {
            let _ = std::fs::remove_file(&tmp);
            if to.exists() { Ok(()) } else { Err(e) } // второй экземпляр успел первым
        }
    }
}

/// Скачанное самим лаунчером обновление (app\current: «<выпуск> b<выпуск>»), если оно новее вшитого и запускалось.
/// Запуск помечается app\try-<N>; лаунчер, начав работу, пишет app\ok-<N>. Был запуск, а ok нет (выпуск не
/// стартует) — выпуск в app\bad (самообновление его больше не берёт), играем на вшитом.
fn updated(base: &Path) -> Option<String> {
    let c = std::fs::read_to_string(base.join("current")).ok()?;
    let mut it = c.split_whitespace();
    let (b, name) = (it.next()?.parse::<u64>().ok()?, it.next()?.to_string());
    let ours: u64 = BUILD.parse().unwrap_or(0);
    if b <= ours || name != format!("b{b}") {
        let _ = std::fs::remove_file(base.join("current")); // вшитый не старее — пометка не нужна
        return None;
    }
    if !base.join(&name).join("CadanceApp.exe").is_file() {
        return None;
    }
    let (tried, ok) = (base.join(format!("try-{b}")), base.join(format!("ok-{b}")));
    if tried.exists() && !ok.exists() {
        let _ = std::fs::write(base.join("bad"), b.to_string());
        let _ = std::fs::remove_file(base.join("current"));
        let _ = std::fs::remove_file(&tried);
        return None;
    }
    if !ok.exists() {
        let _ = std::fs::write(&tried, "");
    }
    Some(name)
}

fn prepare() -> std::io::Result<PathBuf> {
    let base = std::env::var_os("LOCALAPPDATA").map(PathBuf::from).unwrap_or_else(std::env::temp_dir).join("Cadance").join("app");
    let keep = updated(&base).unwrap_or_else(|| HASH.to_string());
    let dir = base.join(&keep);
    let exe = dir.join("CadanceApp.exe");
    let dll = dir.join("WebView2Loader.dll");
    std::fs::create_dir_all(&dir)?;
    if !dll.exists() {
        unpack(WV2, &dll)?;
    }
    if !exe.exists() {
        unpack(APP, &exe)?;
    }
    // старые версии — вон (занятые запущенным лаунчером просто останутся до следующего раза)
    if let Ok(rd) = std::fs::read_dir(&base) {
        for e in rd.flatten() {
            // только папки выпусков (пометки current/try/ok/bad — файлы, их не трогаем)
            if e.file_name() != keep.as_str() && e.path().is_dir() {
                let _ = std::fs::remove_dir_all(e.path());
            }
        }
    }
    Ok(exe)
}

#[link(name = "user32")]
extern "system" {
    fn MessageBoxW(hwnd: *mut u8, text: *const u16, caption: *const u16, flags: u32) -> i32;
}

fn fail(msg: &str) -> ! {
    eprintln!("Cadance: {msg}");
    let w = |s: &str| s.encode_utf16().chain(Some(0)).collect::<Vec<u16>>();
    unsafe { MessageBoxW(std::ptr::null_mut(), w(msg).as_ptr(), w("Cadance").as_ptr(), 0x10) };
    std::process::exit(1)
}

fn main() {
    let exe = prepare().unwrap_or_else(|e| fail(&format!("не удалось распаковать лаунчер: {e}")));
    let mut cmd = std::process::Command::new(&exe);
    cmd.args(std::env::args_os().skip(1));
    if let Ok(me) = std::env::current_exe() {
        cmd.env("CADANCE_EXE", me);
    }
    let code = match cmd.status() {
        Ok(s) => s.code().unwrap_or(1),
        Err(e) => fail(&format!("не удалось запустить лаунчер: {e}")),
    };
    std::process::exit(code)
}
