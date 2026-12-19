//! Cadance26.exe для игроков — один файл (как Cadance.exe 1.8.9, launcher-tauri/stub). Внутри сжаты лаунчер
//! (CadanceApp26.exe) и запасной загрузчик loader26.jar с lib/: при запуске распаковываются в
//! %LOCALAPPDATA%\Cadance26\launcher\<хэш> (один раз на версию), старые версии удаляются, лаунчер запускается с теми же
//! аргументами. Путь к этому exe — в CADANCE_EXE. Самообновление (upd26::Upd::self_update) кладёт новый выпуск в
//! launcher\b<N> и пишет launcher\current — его берём вместо вшитого (пометки try-N/ok-N/bad, как в 1.8.9).
#![cfg_attr(all(not(debug_assertions), not(test)), windows_subsystem = "windows")]
use std::io::Read;
use std::path::{Path, PathBuf};

static PACK: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/pack.z"));
const HASH: &str = env!("CADANCE_HASH");
/// Номер выпуска вшитого лаунчера (CADANCE_BUILD при сборке; своя сборка — 0).
const BUILD: &str = env!("CADANCE_BUILD");
const APP: &str = "CadanceApp26.exe";

/// Пакет build.rs → [(имя, байты)].
fn files(z: &[u8]) -> std::io::Result<Vec<(String, Vec<u8>)>> {
    let mut raw = Vec::new();
    flate2::read::ZlibDecoder::new(z).read_to_end(&mut raw)?;
    let bad = || std::io::Error::new(std::io::ErrorKind::InvalidData, "пакет лаунчера испорчен");
    let mut out = Vec::new();
    let mut i = 0;
    while i < raw.len() {
        let n = u16::from_le_bytes(raw.get(i..i + 2).ok_or_else(bad)?.try_into().unwrap()) as usize;
        let name = String::from_utf8(raw.get(i + 2..i + 2 + n).ok_or_else(bad)?.to_vec()).map_err(|_| bad())?;
        i += 2 + n;
        let len = u64::from_le_bytes(raw.get(i..i + 8).ok_or_else(bad)?.try_into().unwrap()) as usize;
        let data = raw.get(i + 8..i + 8 + len).ok_or_else(bad)?.to_vec();
        i += 8 + len;
        out.push((name, data));
    }
    Ok(out)
}

/// Распаковать во временную папку и переименовать: оборванная распаковка не оставит битый лаунчер.
fn unpack(z: &[u8], to: &Path) -> std::io::Result<()> {
    let tmp = to.with_extension(format!("part{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&tmp);
    for (name, data) in files(z)? {
        let p = tmp.join(&name);
        std::fs::create_dir_all(p.parent().unwrap())?;
        std::fs::write(p, data)?;
    }
    match std::fs::rename(&tmp, to) {
        Ok(()) => Ok(()),
        Err(e) => {
            let _ = std::fs::remove_dir_all(&tmp);
            if to.join(APP).is_file() { Ok(()) } else { Err(e) } // второй экземпляр успел первым
        }
    }
}

/// Скачанное самим лаунчером обновление (current: «<выпуск> b<выпуск>»), если оно новее вшитого (ours) и запускалось.
/// Запуск помечается try-<N>; лаунчер, начав работу, пишет ok-<N> (upd26::started). Был запуск, а ok нет (выпуск не
/// стартует) — выпуск в bad (самообновление его больше не берёт), играем на вшитом.
fn updated(base: &Path, ours: u64) -> Option<String> {
    let c = std::fs::read_to_string(base.join("current")).ok()?;
    let mut it = c.split_whitespace();
    let (b, name) = (it.next()?.parse::<u64>().ok()?, it.next()?.to_string());
    if b <= ours || name != format!("b{b}") {
        let _ = std::fs::remove_file(base.join("current")); // вшитый не старее — пометка не нужна
        return None;
    }
    if !base.join(&name).join(APP).is_file() {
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

fn prepare(base: &Path) -> std::io::Result<PathBuf> {
    let keep = updated(base, BUILD.parse().unwrap_or(0)).unwrap_or_else(|| HASH.to_string());
    let dir = base.join(&keep);
    std::fs::create_dir_all(base)?;
    if !dir.join(APP).is_file() || (keep == HASH && !dir.join("loader26.jar").is_file()) {
        let _ = std::fs::remove_dir_all(&dir);
        unpack(PACK, &dir)?;
    }
    // старые версии — вон (занятые запущенным лаунчером останутся до следующего раза); пометки и кэши — файлы, не трогаем
    if let Ok(rd) = std::fs::read_dir(base) {
        for e in rd.flatten() {
            if e.file_name() != keep.as_str() && e.path().is_dir() {
                let _ = std::fs::remove_dir_all(e.path());
            }
        }
    }
    Ok(dir.join(APP))
}

#[cfg(windows)]
#[link(name = "user32")]
extern "system" {
    fn MessageBoxW(hwnd: *mut u8, text: *const u16, caption: *const u16, flags: u32) -> i32;
}

fn fail(msg: &str) -> ! {
    eprintln!("Cadance26: {msg}");
    // CADANCE_NO_BOX=1 — без окна (проверки)
    #[cfg(windows)]
    if std::env::var("CADANCE_NO_BOX").as_deref() != Ok("1") {
        let w = |s: &str| s.encode_utf16().chain(Some(0)).collect::<Vec<u16>>();
        unsafe { MessageBoxW(std::ptr::null_mut(), w(msg).as_ptr(), w("Cadance 26").as_ptr(), 0x10) };
    }
    std::process::exit(1)
}

fn main() {
    let base = std::env::var_os("LOCALAPPDATA").map(PathBuf::from).unwrap_or_else(std::env::temp_dir).join("Cadance26").join("launcher");
    let exe = prepare(&base).unwrap_or_else(|e| fail(&format!("не удалось распаковать лаунчер: {e}")));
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pack_has_app_and_loader() {
        let f = files(PACK).unwrap();
        let names: Vec<&str> = f.iter().map(|x| x.0.as_str()).collect();
        assert_eq!(&names[..2], [APP, "loader26.jar"]);
        assert!(names.iter().any(|n| n.starts_with("lib/asm-")));
    }

    /// current / try-N / ok-N / bad — как Cadance.exe 1.8.9.
    #[test]
    fn marks() {
        let base = std::env::temp_dir().join(format!("cadance26-stub-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&base);
        std::fs::create_dir_all(base.join("b5")).unwrap();
        assert_eq!(updated(&base, 0), None); // нет current
        std::fs::write(base.join("current"), "5 b5").unwrap();
        assert_eq!(updated(&base, 0), None); // нет exe
        std::fs::write(base.join("b5").join(APP), "x").unwrap();
        assert_eq!(updated(&base, 0).as_deref(), Some("b5"));
        assert!(base.join("try-5").exists());
        // запускался, а ok нет — bad, вшитый
        assert_eq!(updated(&base, 0), None);
        assert_eq!(std::fs::read_to_string(base.join("bad")).unwrap(), "5");
        assert!(!base.join("current").exists() && !base.join("try-5").exists());
        // ok есть — берём всегда
        std::fs::write(base.join("current"), "5 b5").unwrap();
        std::fs::write(base.join("ok-5"), "").unwrap();
        assert_eq!(updated(&base, 0).as_deref(), Some("b5"));
        assert_eq!(updated(&base, 0).as_deref(), Some("b5"));
        // вшитый не старее — пометку убрать
        assert_eq!(updated(&base, 5), None);
        assert!(!base.join("current").exists());
        let _ = std::fs::remove_dir_all(&base);
    }
}
