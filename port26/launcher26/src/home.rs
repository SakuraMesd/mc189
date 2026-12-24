//! Порядок в папке Cadance26 (как launcher/src/home.rs 1.8.9): своё у игрока — в game/, всё, чем управляет лаунчер, —
//! в system/ и только из списка: лишнее удаляется перед каждым запуском. Рядом: launcher/ (сам лаунчер, stub), upd26/
//! (подписанные обновления), settings.json.
use crate::install::{Paths, Res};
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Duration;

/// Прежние места (до этого пакета всё лежало прямо в Cadance26) → новые.
const MOVES: [(&str, &str); 5] = [
    ("assets", "system/assets"),
    ("libraries", "system/libraries"),
    ("versions", "system/versions"),
    ("runtime", "system/runtime"),
    ("verified-v1.txt", "system/verified-v1.txt"),
];

static DONE: Mutex<Option<(PathBuf, bool)>> = Mutex::new(None);

/// Переехать (раз за запуск лаунчера): переименованием, без копирования. true — не вышло (открыта игра), пока всё по-старому.
pub fn legacy(root: &Path) -> bool {
    let mut d = DONE.lock().unwrap();
    if let Some((r, l)) = d.as_ref() {
        if r == root {
            return *l;
        }
    }
    let l = !relocate(root);
    *d = Some((root.to_path_buf(), l));
    l
}

pub fn relocate(root: &Path) -> bool {
    let mut moved: Vec<(PathBuf, PathBuf)> = Vec::new();
    let mut stale = Vec::new();
    for (a, b) in MOVES {
        let (a, b) = (root.join(a), root.join(b));
        if !a.exists() {
            continue;
        }
        if b.exists() {
            stale.push(a); // старый лаунчер запускали уже после переезда — его копия лишняя
            continue;
        }
        let _ = std::fs::create_dir_all(b.parent().unwrap());
        let mut ok = false;
        for _ in 0..4 {
            if std::fs::rename(&a, &b).is_ok() {
                ok = true;
                break;
            }
            std::thread::sleep(Duration::from_millis(150)); // антивирус мог держать файл
        }
        if !ok {
            eprintln!("[файлы] не переместить {} — открыта игра? Пока по-старому", a.display());
            for (a, b) in moved.iter().rev() {
                let _ = std::fs::rename(b, a);
            }
            return false;
        }
        moved.push((a, b));
    }
    for f in stale {
        remove(&f);
    }
    true
}

/// Удалить файл или папку (по ссылкам не ходит — удаляет саму ссылку).
fn remove(f: &Path) -> bool {
    match std::fs::symlink_metadata(f) {
        Ok(m) if m.file_type().is_symlink() => std::fs::remove_dir(f).or_else(|_| std::fs::remove_file(f)).is_ok(),
        Ok(m) if m.is_dir() => std::fs::remove_dir_all(f).is_ok(),
        Ok(_) => std::fs::remove_file(f).is_ok(),
        Err(_) => false,
    }
}

// ---------- журнал запуска ----------

/// Файл для вывода игры: прошлый журнал — в cadance26-game.prev.log. Возвращает (файл, путь).
pub fn game_log(p: &Paths) -> Res<(std::fs::File, PathBuf)> {
    let log = p.game_log();
    let dir = log.parent().unwrap();
    std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    if log.is_file() {
        let _ = std::fs::rename(&log, dir.join("cadance26-game.prev.log"));
    }
    let f = std::fs::File::create(&log).map_err(|e| format!("{}: {e}", log.display()))?;
    Ok((f, log))
}

// ---------- уборка ----------

static KNOWN: Mutex<Option<HashSet<PathBuf>>> = Mutex::new(None);

/// Начало установки: список нужных файлов — заново.
pub fn forget() {
    *KNOWN.lock().unwrap() = Some(HashSet::new());
}

/// Этот файл лаунчер скачал, сверил или положил сам: остальное в system/ — лишнее.
pub fn know(f: &Path) {
    KNOWN.lock().unwrap().get_or_insert_with(HashSet::new).insert(norm(f));
}

/// Один вид пути: в списках Mojang «/», на диске «\».
fn norm(f: &Path) -> PathBuf {
    f.components().collect()
}

fn is_known(f: &Path) -> bool {
    KNOWN.lock().unwrap().as_ref().is_some_and(|k| k.contains(&norm(f)))
}

/// То, что игра могла бы выполнить.
fn code(name: &str) -> bool {
    let n = name.to_lowercase();
    ["jar", "class", "dll", "exe", "bat", "cmd", "com", "scr", "vbs", "js", "ps1", "sh", "so", "dylib", "jnilib", "agent", "disabled"]
        .iter()
        .any(|e| n.strip_suffix(e).is_some_and(|r| r.ends_with('.')))
}

struct Home {
    root: PathBuf,
    removed: Vec<String>,
}

fn list(d: &Path) -> Vec<PathBuf> {
    std::fs::read_dir(d).map(|r| r.flatten().map(|e| e.path()).collect()).unwrap_or_default()
}

/// Записи папки и «настоящая папка, не ссылка» — из самого списка (ссылку на папку не обходим; без отдельного обращения к диску).
fn list_kinds(d: &Path) -> Vec<(PathBuf, bool)> {
    std::fs::read_dir(d)
        .map(|r| r.flatten().map(|e| (e.path(), e.file_type().is_ok_and(|t| t.is_dir() && !t.is_symlink()))).collect())
        .unwrap_or_default()
}

fn name(f: &Path) -> String {
    f.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default()
}

impl Home {
    fn drop(&mut self, f: &Path) {
        if remove(f) {
            self.removed.push(f.strip_prefix(&self.root).unwrap_or(f).to_string_lossy().replace('\\', "/"));
        }
    }

    /// В папке — только эти имена.
    fn only(&mut self, dir: &Path, names: &[&str]) {
        for f in list(dir) {
            if !names.contains(&name(&f).as_str()) {
                self.drop(&f);
            }
        }
    }

    /// В папке (и глубже) — только известные файлы; пустые папки тоже убрать. Вид записи — из самого списка папки
    /// (без лишнего обращения к диску на каждый из тысяч файлов, FAST-START26); вернуть, сколько записей осталось.
    fn known(&mut self, dir: &Path) -> usize {
        let mut left = 0;
        for (f, dir_kind) in list_kinds(dir) {
            if dir_kind {
                // удалить только опустевшую
                if self.known(&f) > 0 || std::fs::remove_dir(&f).is_err() {
                    left += 1;
                }
            } else if !is_known(&f) {
                self.drop(&f);
            } else {
                left += 1;
            }
        }
        left
    }

    /// Код там, где ему делать нечего. skip — папки, куда не заходим.
    fn no_code(&mut self, dir: &Path, skip: &[PathBuf]) {
        for (f, dir_kind) in list_kinds(dir) {
            if dir_kind {
                if !skip.contains(&f) {
                    self.no_code(&f, skip);
                }
            } else if code(&name(&f)) {
                self.drop(&f);
            }
        }
    }
}

/// Перед запуском игры. complete — всё скачано и список нужного полный (иначе system/ не трогать: нужное сочли бы
/// лишним). java — папка нужной Java. Возвращает, что удалено.
pub fn clean(p: &Paths, complete: bool, java: &str) -> Vec<String> {
    let mut h = Home { root: p.root.clone(), removed: Vec::new() };
    let legacy = p.legacy();
    if !legacy && complete {
        let s = p.sys();
        h.only(&s, &["assets", "libraries", "versions", "runtime", "loader26", "aot", "verified-v1.txt"]);
        h.known(&p.libs());
        h.only(&s.join("versions"), &[crate::install::VERSION]);
        h.known(&s.join("versions"));
        h.only(&p.assets(), &["indexes", "objects", "log_configs"]);
        for d in ["indexes", "objects", "log_configs"] {
            h.known(&p.assets().join(d));
        }
        h.only(&s.join("runtime"), &[java]);
        h.known(&s.join("runtime"));
        h.known(&s.join("loader26"));
    }
    // в корне — только свои папки и файлы данных, без кода
    for f in list(&p.root) {
        if f.is_file() && code(&name(&f)) {
            h.drop(&f);
        }
    }
    let g = p.game();
    h.drop(&g.join("mods")); // загрузчик 26 модов игрока не запускает
    let skip: Vec<PathBuf> = ["resourcepacks", "shaderpacks", "saves"].iter().map(|n| g.join(n)).collect();
    h.no_code(&g, &skip);
    for d in [g.join("logs"), g.join("crash-reports"), g.join("reports")] {
        for f in list(&d) {
            let old = std::fs::metadata(&f)
                .and_then(|m| m.modified())
                .ok()
                .and_then(|t| t.elapsed().ok())
                .is_some_and(|a| a > Duration::from_secs(14 * 86400));
            if f.is_file() && old {
                h.drop(&f);
            }
        }
    }
    for f in list(&g) {
        let n = name(&f);
        let old = std::fs::metadata(&f)
            .and_then(|m| m.modified())
            .ok()
            .and_then(|t| t.elapsed().ok())
            .is_some_and(|a| a > Duration::from_secs(14 * 86400));
        if f.is_file() && n.starts_with("hs_err") && old {
            h.drop(&f);
        }
    }
    h.removed
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names() {
        assert!(code("Cheat.JAR") && code("a.jar.disabled") && code("x.dll") && !code("заметка.txt") && !code("jar") && !code("pack.zip"));
        assert_eq!(norm(Path::new("a/b/c.jar")), norm(&Path::new("a").join("b").join("c.jar")));
    }

    fn w(r: &Path, p: &str) {
        let f = r.join(p);
        std::fs::create_dir_all(f.parent().unwrap()).unwrap();
        std::fs::write(f, p).unwrap();
    }

    #[test]
    fn moves_and_cleans() {
        let r = std::env::temp_dir().join(format!("cadance26-home-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&r);
        for p in ["assets/indexes/30.json", "libraries/l.jar", "runtime/java-runtime-epsilon/bin/javaw.exe", "versions/26.4.1/26.4.1.json", "verified-v1.txt", "game/options.txt", "settings.json", "launcher/b1/CadanceApp26.exe"] {
            w(&r, p);
        }
        assert!(!legacy(&r));
        for p in ["system/assets/indexes/30.json", "system/libraries/l.jar", "system/runtime/java-runtime-epsilon/bin/javaw.exe", "system/verified-v1.txt", "game/options.txt"] {
            assert!(r.join(p).is_file(), "{p}");
        }
        assert!(!r.join("assets").exists() && !r.join("libraries").exists());
        // старый лаунчер снова скачал своё — убрать, новое не трогать
        w(&r, "assets/b");
        assert!(relocate(&r));
        assert!(!r.join("assets").exists() && r.join("system/assets/indexes/30.json").is_file());

        // уборка: лишнее в system/, чужие jar и моды в game/, старые журналы
        let p = Paths { root: r.clone() };
        for f in ["system/libraries/cheat.jar", "system/versions/1.8.9/x.json", "system/runtime/jre-legacy/x", "system/junk.txt",
            "game/mods/x.jar", "game/evil.dll", "game/mc189/skin.png", "game/resourcepacks/pack.jar", "game/logs/old.log", "game/logs/new.log", "evil.exe"] {
            w(&r, f);
        }
        let old = std::time::SystemTime::now() - Duration::from_secs(20 * 86400);
        std::fs::File::options().write(true).open(r.join("game/logs/old.log")).unwrap().set_modified(old).unwrap();
        forget();
        for f in ["system/libraries/l.jar", "system/versions/26.4.1/26.4.1.json", "system/assets/indexes/30.json", "system/runtime/java-runtime-epsilon/bin/javaw.exe"] {
            know(&r.join(f));
        }
        let gone = clean(&p, true, "java-runtime-epsilon");
        for f in ["system/libraries/cheat.jar", "system/versions/1.8.9", "system/runtime/jre-legacy", "system/junk.txt", "game/mods", "game/evil.dll", "game/logs/old.log", "evil.exe"] {
            assert!(!r.join(f).exists() && gone.iter().any(|g| g == f), "{f}: {gone:?}");
        }
        for f in ["system/libraries/l.jar", "system/runtime/java-runtime-epsilon/bin/javaw.exe", "game/mc189/skin.png", "game/resourcepacks/pack.jar", "game/logs/new.log", "settings.json", "launcher/b1/CadanceApp26.exe", "system/verified-v1.txt"] {
            assert!(r.join(f).exists(), "{f}");
        }
        // журнал запуска: прошлый — в .prev
        let (_, log) = game_log(&p).unwrap();
        std::fs::write(&log, "раз").unwrap();
        game_log(&p).unwrap();
        assert_eq!(std::fs::read_to_string(r.join("game/logs/cadance26-game.prev.log")).unwrap(), "раз");
        let _ = std::fs::remove_dir_all(&r);
    }
}
