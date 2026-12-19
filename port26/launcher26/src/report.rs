//! «Собрать отчёт» (как trouble::report 1.8.9): game/reports/cadance26-report-<время>.zip — журналы, отчёты о сбоях,
//! настройки, выпуск, ОС и память. Ключи входа вырезаются, папка пользователя заменяется на «~». Никуда сам не
//! отправляется: игрок присылает файл.
use crate::install::{Paths, Res};
use crate::trouble::{crashes, hs_errs, tail};
use serde_json::Value;
use std::io::Write;
use std::path::PathBuf;
use std::time::SystemTime;

/// launcher_log — журнал лаунчера (Progress.log), about — «Cadance26, выпуск N», secrets — ключи, которых в отчёте
/// быть не должно (ключ вошедшего аккаунта и т. п.).
pub fn report(paths: &Paths, launcher_log: &[String], about: &str, secrets: &[String]) -> Res<PathBuf> {
    let dir = paths.game().join("reports");
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let cfg: Value = std::fs::read(paths.root.join("settings.json"))
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or(Value::Null);
    let mut hide: Vec<(String, &str)> = secrets
        .iter()
        .filter(|k| k.len() >= 6)
        .map(|k| (k.clone(), "***"))
        .collect();
    // 64 hex подряд — ключ PBKDF2 (HOKA26_KEY), откуда бы он ни попал в журнал
    let keyish = |s: &str| -> String {
        let b = s.as_bytes();
        let mut out = String::with_capacity(s.len());
        let mut i = 0;
        while i < b.len() {
            let n = b[i..].iter().take_while(|c| c.is_ascii_hexdigit()).count();
            if n >= 64 {
                out.push_str("***");
                i += n;
            } else if n > 0 {
                out.push_str(&s[i..i + n]);
                i += n;
            } else {
                let ch = s[i..].chars().next().unwrap();
                out.push(ch);
                i += ch.len_utf8();
            }
        }
        out
    };
    for k in ["USERPROFILE", "HOME"] {
        if let Some(h) = std::env::var(k).ok().filter(|h| h.len() > 3) {
            hide.push((h.replace('\\', "/"), "~"));
            hide.push((h.replace('\\', "\\\\"), "~"));
            hide.push((h, "~"));
        }
    }
    let clean = |s: String| {
        let mut s = keyish(&s);
        for (k, v) in &hide {
            s = s.replace(k.as_str(), v);
        }
        s
    };
    let mut parts: Vec<(String, String)> = vec![
        ("system.txt".into(), format!("{about}\n{}", computer())),
        ("launcher.log".into(), launcher_log.join("\n")),
    ];
    if let Some(o) = cfg.as_object() {
        let o: serde_json::Map<String, Value> = o
            .iter()
            .filter(|(k, _)| !k.contains("key") && *k != "accounts")
            .map(|(k, v)| (k.clone(), v.clone()))
            .collect();
        parts.push(("settings.json".into(), serde_json::to_string_pretty(&o).unwrap_or_default()));
    }
    let g = paths.game();
    let mut files = vec![
        ("cadance26-game.log".to_string(), paths.game_log()),
        ("cadance26-game.prev.log".into(), g.join("logs").join("cadance26-game.prev.log")),
        ("honoka-loader.log".into(), g.join("honoka-loader.log")),
        ("latest.log".into(), g.join("logs").join("latest.log")),
        ("options.txt".into(), g.join("options.txt")),
    ];
    for f in crashes(paths).into_iter().chain(hs_errs(paths)) {
        files.push((format!("crash/{}", f.file_name().unwrap_or_default().to_string_lossy()), f));
    }
    for (n, f) in files {
        if f.is_file() {
            parts.push((n, tail(&f, 4 << 20)));
        }
    }
    let secs = SystemTime::now()
        .duration_since(SystemTime::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let mut out = dir.join(format!("cadance26-report-{secs}.zip"));
    let mut n = 1;
    while out.exists() {
        out = dir.join(format!("cadance26-report-{secs}-{n}.zip"));
        n += 1;
    }
    let mut z = zip::ZipWriter::new(std::fs::File::create(&out).map_err(|e| e.to_string())?);
    for (n, t) in parts {
        z.start_file(n, zip::write::SimpleFileOptions::default())
            .map_err(|e| e.to_string())?;
        z.write_all(clean(t).as_bytes()).map_err(|e| e.to_string())?;
    }
    z.finish().map_err(|e| e.to_string())?;
    Ok(out)
}

/// ОС, память и процессор.
fn computer() -> String {
    let mut s = format!("система: {} {}\nлаунчер: {}\n", std::env::consts::OS, std::env::consts::ARCH, env!("CARGO_PKG_VERSION"));
    #[cfg(windows)]
    {
        let mut c = std::process::Command::new("cmd");
        c.args(["/C", "ver"]);
        crate::install::no_window(&mut c);
        if let Ok(o) = c.output() {
            s += &format!("{}\n", String::from_utf8_lossy(&o.stdout).trim().replace('\u{fffd}', "?"));
        }
        #[repr(C)]
        struct Mem {
            len: u32,
            load: u32,
            v: [u64; 7],
        }
        #[link(name = "kernel32")]
        extern "system" {
            fn GlobalMemoryStatusEx(m: *mut Mem) -> i32;
        }
        let mut m = Mem { len: std::mem::size_of::<Mem>() as u32, load: 0, v: [0; 7] };
        // SAFETY: структура MEMORYSTATUSEX по документации, длина заполнена
        if unsafe { GlobalMemoryStatusEx(&mut m) } != 0 {
            s += &format!("память: всего {} МБ, свободно {} МБ\n", m.v[0] >> 20, m.v[1] >> 20);
        }
    }
    #[cfg(not(windows))]
    {
        if let Ok(t) = std::fs::read_to_string("/proc/meminfo") {
            for l in t.lines().take(2) {
                s += &format!("память: {l}\n");
            }
        }
    }
    s += &format!(
        "потоков процессора: {}\n",
        std::thread::available_parallelism().map(|n| n.get()).unwrap_or(0)
    );
    s
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Read;

    #[test]
    fn report_without_keys() {
        let root = std::env::temp_dir().join(format!("cadance26-report-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let p = Paths { root: root.clone() };
        let g = p.game();
        std::fs::create_dir_all(g.join("crash-reports")).unwrap();
        std::fs::create_dir_all(g.join("logs")).unwrap();
        let key = "a1".repeat(32);
        let home = std::env::var("USERPROFILE").or_else(|_| std::env::var("HOME")).unwrap();
        std::fs::write(p.game_log(), format!("HOKA26_KEY={key}\nпапка {home}\\AppData\nGame crashed!\n")).unwrap();
        std::fs::write(g.join("honoka-loader.log"), "loader26 старт\nkey-1234567\n").unwrap();
        std::fs::write(g.join("crash-reports").join("crash-1.txt"), "java.lang.NullPointerException").unwrap();
        std::fs::write(g.join("hs_err_pid7.log"), "# C  [nvoglv64.dll+0x1]").unwrap();
        std::fs::write(root.join("settings.json"), r#"{"nick":"a","mem_mb":4096,"key":"key-1234567","remembered":["a"]}"#).unwrap();
        let z = report(&p, &["строка".into()], "Cadance26, выпуск 0", &["key-1234567".into()]).unwrap();
        assert!(z.file_name().unwrap().to_string_lossy().starts_with("cadance26-report-"));
        let mut a = zip::ZipArchive::new(std::fs::File::open(z).unwrap()).unwrap();
        let mut all = String::new();
        for i in 0..a.len() {
            let mut f = a.by_index(i).unwrap();
            all += &format!("[{}]", f.name());
            f.read_to_string(&mut all).unwrap();
        }
        for want in ["mem_mb", "crash/crash-1.txt", "crash/hs_err_pid7.log", "[honoka-loader.log]", "[cadance26-game.log]", "выпуск 0", "потоков процессора", "~\\AppData"] {
            assert!(all.contains(want), "нет {want}: {all}");
        }
        assert!(!all.contains("1234567") && !all.contains(&key) && !all.contains(&home), "{all}");
        let _ = std::fs::remove_dir_all(root);
    }
}
