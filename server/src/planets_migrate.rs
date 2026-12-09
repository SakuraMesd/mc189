//! Перенос боевого мира на планеты v3 (docs/PLANETS-V3.md G): `mc189-server --planets-v3-migrate <папка мира>
//! [--zone body|entry] [--apply] [--players <папка>] [--navpoints <файл>]`.
//!
//! Блочных планет в космосе больше нет — всё, что в старых объёмах и в зоне входа (s ≤ 300 от модели), недосягаемо или
//! висит в пустоте. Без `--apply` инструмент ТОЛЬКО считает и пишет отчёт (консоль и `planets-v3-report.txt` в папке
//! космоса). С `--apply`: файлы кубов зоны ПЕРЕНОСЯТСЯ (не удаляются) в `<папка космоса>_planets_v2_removed/`, записи
//! зоны убираются из chests.json / furnaces.json / placed.bin / ships.json / navpoints.json и профилей игроков (старые
//! файлы — туда же, правка атомарна: временный файл и rename), ставится метка `planets_v3_done`. Каждый прогон с
//! `--apply` пишет в свою подпапку `run-<время>/` (ничего прежнего не перезаписывается), строка MANIFEST.txt
//! дописывается сразу после каждой копии или переноса. Сервер должен быть остановлен: `--apply` отказывается, пока
//! папку держит сервер (замок `mc189-server.lock`, его берёт сервер при старте) или отвечает его порт (MC189_ADDR /
//! SERVER_PORT, если заданы). Вернуть — переложить файлы обратно по MANIFEST.txt (блок прогона, снизу вверх).
//!
//! `<папка мира>` — папка космоса (`world_space`) или базовая (`world`, тогда берётся `world_space` рядом). Профили —
//! `<корень>/players` (или MC189_PLAYERS), точки — `<корень>/navpoints.json` (или MC189_NAVPOINTS), корень — папка
//! над папкой космоса; spawn.json (хаб) берётся оттуда же, если не задан MC189_SPAWN.
use crate::space::{self, Body};
use crate::space_legacy;
use flate2::read::ZlibDecoder;
use serde_json::Value;
use std::collections::BTreeMap;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

/// Метка «перенос сделан» в папке космоса.
pub const MARKER: &str = "planets_v3_done";
/// Граница зоны входа: s ≤ 300 до модели.
const ENTRY_S: f64 = 300.0;
const REPORT: &str = "planets-v3-report.txt";
/// Замок папки космоса: сервер держит его всё время работы, инструмент — на время `--apply`.
pub const LOCK: &str = "mc189-server.lock";

/// Взять замок папки космоса (без ожидания). Ok(Some) — взят, держится, пока жив File; Ok(None) — файловая система
/// замков не умеет (работаем без него); Err — папку держит другой процесс (сервер или перенос).
pub fn lock_world(dir: &Path) -> Result<Option<std::fs::File>, String> {
    let _ = std::fs::create_dir_all(dir);
    let path = dir.join(LOCK);
    let f = match std::fs::OpenOptions::new().create(true).truncate(false).read(true).write(true).open(&path) {
        Ok(f) => f,
        Err(e) => {
            eprintln!("замок {}: не открыть ({e}), без замка", path.display());
            return Ok(None);
        }
    };
    match f.try_lock() {
        Ok(()) => Ok(Some(f)),
        Err(std::fs::TryLockError::WouldBlock) => Err(format!("папку {} держит запущенный сервер (или другой перенос): замок {LOCK} занят", dir.display())),
        Err(std::fs::TryLockError::Error(e)) => {
            eprintln!("замок {}: {e}, без замка", path.display());
            Ok(None)
        }
    }
}

/// Отвечает ли сервер на адресе (0.0.0.0 → 127.0.0.1), за полсекунды.
fn port_answers(addr: &str) -> bool {
    use std::net::ToSocketAddrs;
    let addr = addr.trim().replacen("0.0.0.0", "127.0.0.1", 1).replacen("[::]", "[::1]", 1);
    let Ok(list) = addr.to_socket_addrs() else { return false };
    list.into_iter().any(|a| std::net::TcpStream::connect_timeout(&a, std::time::Duration::from_millis(500)).is_ok())
}

/// Адрес сервера из окружения (как в main), только если он задан явно: MC189_ADDR или SERVER_PORT.
fn server_addr_from_env() -> Option<String> {
    std::env::var("MC189_ADDR").ok().or_else(|| std::env::var("SERVER_PORT").ok().map(|p| format!("127.0.0.1:{}", p.trim())))
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Zone {
    /// где мог быть блок старого генератора: s ≤ A + 13
    Body,
    /// всё до зоны входа: s ≤ 300
    Entry,
}

#[derive(Clone, Copy, PartialEq, Debug)]
enum Part {
    Body,
    Belt,
}

pub struct Opts {
    /// папка космоса
    pub dir: PathBuf,
    pub zone: Zone,
    pub apply: bool,
    pub players: PathBuf,
    pub navpoints: PathBuf,
    /// адрес сервера: отвечает — `--apply` отказывается (None — не проверять)
    pub server_addr: Option<String>,
}

fn planet_list() -> Vec<&'static Body> {
    space::planets().collect()
}

/// В какой зоне какой планеты точка: (ранг, часть).
fn locate(x: f64, y: f64, z: f64) -> Option<(usize, Part)> {
    for (rank, b) in space::planets().enumerate() {
        let s = space::shell_dist(b, x, y, z);
        if s <= b.amp as f64 + 13.0 {
            return Some((rank, Part::Body));
        }
        if s <= ENTRY_S {
            return Some((rank, Part::Belt));
        }
    }
    None
}

fn selected(zone: Zone, part: Part) -> bool {
    zone == Zone::Entry || part == Part::Body
}

/// Куб (16×16×16 от (x0,y0,z0), с запасом по слою y0−1 и y0+16) задевает зону: ближайшая точка коробки к центру планеты.
fn locate_cube(cx: i32, cy: i32, cz: i32) -> Option<(usize, Part)> {
    let (x0, y0, z0) = ((cx * 16) as f64, (cy * 16) as f64, (cz * 16) as f64);
    for (rank, b) in space::planets().enumerate() {
        let near = |c: i32, lo: f64, hi: f64| (c as f64).clamp(lo, hi);
        let s = space::shell_dist(b, near(b.x, x0, x0 + 16.0), near(b.y, y0 - 1.0, y0 + 17.0), near(b.z, z0, z0 + 16.0));
        if s <= b.amp as f64 + 13.0 {
            return Some((rank, Part::Body));
        }
        if s <= ENTRY_S {
            return Some((rank, Part::Belt));
        }
    }
    None
}

fn is_space_world(v: &Value) -> bool {
    match v {
        Value::String(s) => s == "space",
        Value::Number(n) => n.as_u64() == Some(crate::SPACE as u64),
        Value::Null => true, // у точек навигации без поля мир — космос
        _ => false,
    }
}

fn xyz(e: &Value) -> Option<(f64, f64, f64)> {
    Some((e["x"].as_f64()?, e["y"].as_f64()?, e["z"].as_f64()?))
}

fn block_zone(x: i64, y: i64, z: i64) -> Option<(usize, Part)> {
    locate(x as f64 + 0.5, y as f64 + 0.5, z as f64 + 0.5)
}

#[derive(Default)]
struct PlanetAcc {
    files_body: usize,
    bytes_body: u64,
    files_belt: usize,
    bytes_belt: u64,
    differ_cubes: usize,
    differ_blocks: usize,
    unreadable: usize,
    move_files: Vec<PathBuf>,
    lines: Vec<String>,
}

/// Чтение куба c.X.Y.Z.bin → блоки; None — файл не читается.
fn read_cube(path: &Path) -> Option<Vec<u16>> {
    let z = std::fs::read(path).ok()?;
    let mut raw = Vec::new();
    ZlibDecoder::new(&z[..]).read_to_end(&mut raw).ok()?;
    (raw.len() == 8192).then(|| raw.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect())
}

fn read_json(path: &Path) -> Option<Value> {
    serde_json::from_slice(&std::fs::read(path).ok()?).ok()
}

/// Атомарная запись: временный файл рядом и rename.
fn write_atomic(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    let tmp = path.with_extension("planets-v3-tmp");
    std::fs::write(&tmp, bytes)?;
    std::fs::rename(&tmp, path)
}

/// Переместить файл (rename; между дисками — копия и удаление после проверки размера).
fn move_file(from: &Path, to: &Path) -> std::io::Result<()> {
    if let Some(p) = to.parent() {
        std::fs::create_dir_all(p)?;
    }
    if std::fs::rename(from, to).is_ok() {
        return Ok(());
    }
    let n = std::fs::copy(from, to)?;
    if n != std::fs::metadata(from)?.len() {
        return Err(std::io::Error::other("размер копии не совпал"));
    }
    std::fs::remove_file(from)
}

/// Перенести кубы в `<rd>/cubes/` (ничего не перезаписывая); строка MANIFEST — сразу после каждого переноса.
fn move_cubes(files: &[PathBuf], rd: &Path, run: &str, note: &mut dyn FnMut(String) -> Result<(), String>) -> Result<usize, String> {
    let mut moved = 0;
    for f in files {
        let name = f.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default();
        let to = rd.join("cubes").join(&name);
        if to.exists() {
            return Err(format!("перенос {name}: {} уже есть", to.display()));
        }
        move_file(f, &to).map_err(|e| format!("перенос {name}: {e}"))?;
        note(format!("{run}/cubes/{name} -> {}", f.display()))?;
        moved += 1;
    }
    Ok(moved)
}

fn removed_dir(dir: &Path) -> PathBuf {
    let mut s = dir.as_os_str().to_os_string();
    s.push("_planets_v2_removed");
    PathBuf::from(s)
}

/// Папка космоса по аргументу: `<arg>_space`, если есть такая, иначе сам аргумент, если это папка космоса (имя
/// кончается на `_space`). Косые черты в конце не считаются (`world/` = `world`). Иначе — ошибка: иначе инструмент
/// принял бы Землю за космос.
pub fn space_dir(arg: &str) -> Result<PathBuf, String> {
    let a = arg.trim_end_matches(['/', '\\']);
    if a.is_empty() {
        return Err(format!("папка мира «{arg}»: пусто"));
    }
    let sp = PathBuf::from(format!("{a}_space"));
    if sp.is_dir() {
        return Ok(sp);
    }
    let own = PathBuf::from(a);
    if own.file_name().is_some_and(|n| n.to_string_lossy().ends_with("_space")) {
        return Ok(own);
    }
    Err(format!("{a}: это не папка космоса (нет {a}_space, и имя не кончается на _space)"))
}

pub fn opts_from_args(args: &[String]) -> Result<Opts, String> {
    let i = args.iter().position(|a| a == "--planets-v3-migrate").ok_or("нет --planets-v3-migrate")?;
    let arg = args.get(i + 1).filter(|a| !a.starts_with("--")).ok_or("использование: --planets-v3-migrate <папка мира> [--zone body|entry] [--apply]")?;
    let dir = space_dir(arg)?;
    let opt = |name: &str| args.iter().position(|a| a == name).and_then(|j| args.get(j + 1)).cloned();
    let zone = match opt("--zone").as_deref() {
        None | Some("entry") => Zone::Entry,
        Some("body") => Zone::Body,
        Some(z) => return Err(format!("--zone: body или entry, а не «{z}»")),
    };
    let root = std::fs::canonicalize(&dir).ok().and_then(|p| p.parent().map(Path::to_path_buf)).unwrap_or_else(|| PathBuf::from("."));
    let players = opt("--players").map(PathBuf::from).or_else(|| std::env::var("MC189_PLAYERS").ok().map(PathBuf::from)).unwrap_or_else(|| root.join("players"));
    let navpoints = opt("--navpoints").map(PathBuf::from).or_else(|| std::env::var("MC189_NAVPOINTS").ok().map(PathBuf::from)).unwrap_or_else(|| root.join("navpoints.json"));
    if std::env::var("MC189_SPAWN").is_err() && root.join("spawn.json").exists() {
        std::env::set_var("MC189_SPAWN", root.join("spawn.json"));
    }
    Ok(Opts { dir, zone, apply: args.iter().any(|a| a == "--apply"), players, navpoints, server_addr: server_addr_from_env() })
}

/// Итог прогона (для тестов): текст отчёта и что было сделано.
pub struct Outcome {
    pub report: String,
    #[allow(dead_code)] // читается тестами
    pub moved_cubes: usize,
}

pub fn run(o: &Opts) -> Result<Outcome, String> {
    if !o.dir.is_dir() {
        return Err(format!("нет папки мира: {}", o.dir.display()));
    }
    let rm = removed_dir(&o.dir);
    // применение — только при остановленном сервере: замок папки (держится до конца прогона) и порт
    let _lock = if o.apply {
        if let Some(a) = o.server_addr.as_deref().filter(|a| port_answers(a)) {
            return Err(format!("сервер отвечает на {a} — останови его перед --apply"));
        }
        lock_world(&o.dir)?
    } else {
        None
    };
    let mut out: Vec<String> = Vec::new();
    let mut say = |s: String| out.push(s);
    say(format!(
        "Перенос на планеты v3: {} (зона: {}), {}",
        o.dir.display(),
        if o.zone == Zone::Entry { "entry, s ≤ 300" } else { "body, где мог быть блок старого генератора" },
        if o.apply { "ПРИМЕНЕНИЕ" } else { "только отчёт" }
    ));
    if o.dir.join(MARKER).exists() {
        say(format!("Метка {MARKER} уже стоит: перенос уже делали, ниже — что осталось."));
    }
    let planets = planet_list();
    let mut acc: BTreeMap<usize, PlanetAcc> = BTreeMap::new();

    // ---- кубы
    let mut old_cols = 0;
    let mut total_files = 0;
    if let Ok(rd) = std::fs::read_dir(&o.dir) {
        let mut files: Vec<(String, PathBuf)> = rd.flatten().map(|e| (e.file_name().to_string_lossy().to_string(), e.path())).collect();
        files.sort();
        for (name, path) in files {
            let Some(mid) = name.strip_prefix("c.").and_then(|n| n.strip_suffix(".bin")) else { continue };
            let nums: Vec<i32> = mid.split('.').filter_map(|v| v.parse().ok()).collect();
            if nums.len() == 2 {
                old_cols += 1;
                continue;
            }
            if nums.len() != 3 {
                continue;
            }
            total_files += 1;
            let Some((rank, part)) = locate_cube(nums[0], nums[1], nums[2]) else { continue };
            let a = acc.entry(rank).or_default();
            let size = std::fs::metadata(&path).map(|m| m.len()).unwrap_or(0);
            match part {
                Part::Body => {
                    a.files_body += 1;
                    a.bytes_body += size;
                }
                Part::Belt => {
                    a.files_belt += 1;
                    a.bytes_belt += size;
                }
            }
            match read_cube(&path) {
                Some(c) => {
                    let d = space_legacy::diff_blocks(&c, nums[0], nums[1], nums[2]);
                    if d > 0 {
                        a.differ_cubes += 1;
                        a.differ_blocks += d;
                    }
                }
                None => {
                    a.unreadable += 1;
                    a.lines.push(format!("    куб {name}: не читается — НЕ переносится"));
                    continue;
                }
            }
            if selected(o.zone, part) {
                a.move_files.push(path);
            }
        }
    }
    say(format!("Файлов кубов в папке космоса: {total_files}{}", if old_cols > 0 { format!(" (+{old_cols} старых столбцов c.X.Z.bin — сервер переведёт их в кубы при запуске, инструмент их не трогает)") } else { String::new() }));

    // ---- chests / furnaces
    let chests_path = o.dir.join("chests.json");
    let mut chests = read_json(&chests_path);
    let mut chest_drop = 0;
    if let Some(v) = chests.as_mut() {
        let keep_filter = |arr: &mut Vec<Value>, what: &str, acc: &mut BTreeMap<usize, PlanetAcc>, drop: &mut usize, detail: &dyn Fn(&Value) -> String| {
            arr.retain(|e| {
                let Some((x, y, z)) = xyz(e).or_else(|| Some((e.get(0)?.as_f64()?, e.get(1)?.as_f64()?, e.get(2)?.as_f64()?))) else { return true };
                let Some((rank, part)) = block_zone(x as i64, y as i64, z as i64) else { return true };
                acc.entry(rank).or_default().lines.push(format!("    {what} ({} {} {}){}", x as i64, y as i64, z as i64, detail(e)));
                if selected(o.zone, part) {
                    *drop += 1;
                    false
                } else {
                    true
                }
            });
        };
        if let Some(arr) = v["chests"].as_array_mut() {
            keep_filter(arr, "сундук", &mut acc, &mut chest_drop, &|e| {
                let n = e["slots"].as_array().map_or(0, |a| a.len());
                format!(": стопок {n}{}", if e["loot"].is_string() { ", нераскрытый лут руины" } else { "" })
            });
        }
        if let Some(arr) = v["looted"].as_array_mut() {
            keep_filter(arr, "looted", &mut acc, &mut chest_drop, &|_| String::new());
        }
    }
    let furn_path = o.dir.join("furnaces.json");
    let mut furn = read_json(&furn_path);
    let mut furn_drop = 0;
    if let Some(arr) = furn.as_mut().and_then(|v| v["furnaces"].as_array_mut()) {
        arr.retain(|e| {
            let Some((x, y, z)) = xyz(e) else { return true };
            let Some((rank, part)) = block_zone(x as i64, y as i64, z as i64) else { return true };
            let n = ["in", "fuel", "out"].iter().filter(|k| !e[**k].is_null()).count();
            acc.entry(rank).or_default().lines.push(format!("    печь ({} {} {}): занятых слотов {n}", x as i64, y as i64, z as i64));
            if selected(o.zone, part) {
                furn_drop += 1;
                false
            } else {
                true
            }
        });
    }

    // ---- поставленные блоки
    let placed_path = o.dir.join("placed.bin");
    let placed_raw = std::fs::read(&placed_path).ok();
    let mut placed_keep: Vec<u8> = Vec::new();
    let mut placed_drop = 0;
    let mut placed_in: BTreeMap<usize, usize> = BTreeMap::new();
    if let Some(b) = &placed_raw {
        for c in b.chunks_exact(12) {
            let i = |k: usize| i32::from_le_bytes(c[k..k + 4].try_into().unwrap()) as i64;
            match block_zone(i(0), i(4), i(8)) {
                Some((rank, part)) => {
                    *placed_in.entry(rank).or_default() += 1;
                    if selected(o.zone, part) {
                        placed_drop += 1;
                    } else {
                        placed_keep.extend_from_slice(c);
                    }
                }
                None => placed_keep.extend_from_slice(c),
            }
        }
    }

    // ---- корабли
    let ships_path = o.dir.join("ships.json");
    let mut ships = read_json(&ships_path);
    let (mut ships_hangar, mut ships_del) = (0, 0);
    if let Some(arr) = ships.as_mut().and_then(|v| v["ships"].as_array_mut()) {
        let mut keep = Vec::new();
        for mut e in std::mem::take(arr) {
            let world_state = e["state"].as_str().is_none_or(|s| s == "world");
            let hit = world_state.then(|| xyz(&e).and_then(|(x, y, z)| locate(x, y, z))).flatten();
            let Some((rank, part)) = hit else {
                keep.push(e);
                continue;
            };
            let owner = e["owner"].as_str().filter(|s| !s.is_empty()).map(String::from);
            let id = e["id"].as_i64().unwrap_or(-1);
            let what = match (&owner, selected(o.zone, part)) {
                (Some(ow), true) => format!("→ ангар владельца {ow}"),
                (None, true) => "без владельца → удалить".to_string(),
                (_, false) => "вне выбранной зоны, остаётся".to_string(),
            };
            acc.entry(rank).or_default().lines.push(format!("    корабль #{id} ({}), владелец {}, в мире: {what}", e["kind"].as_str().unwrap_or("?"), owner.as_deref().unwrap_or("—")));
            if !selected(o.zone, part) {
                keep.push(e);
            } else if owner.is_some() {
                e["state"] = Value::String("hangar".into());
                ships_hangar += 1;
                keep.push(e);
            } else {
                ships_del += 1;
            }
        }
        *arr = keep;
    }

    // ---- точки навигации
    let mut navs = read_json(&o.navpoints);
    let mut nav_drop = 0;
    if let Some(arr) = navs.as_mut().and_then(|v| v.as_array_mut()) {
        arr.retain(|e| {
            let id = e["id"].as_str().unwrap_or("");
            let planet_id = id.len() > 6 && id[..6].eq_ignore_ascii_case("planet") && id[6..].bytes().all(|c| c.is_ascii_digit());
            if planet_id || !is_space_world(&e["world"]) {
                return true;
            }
            let Some((x, y, z)) = xyz(e) else { return true };
            let Some((rank, part)) = locate(x, y, z) else { return true };
            acc.entry(rank).or_default().lines.push(format!("    точка «{}» ({id}) ({} {} {})", e["title"].as_str().unwrap_or("?"), x as i64, y as i64, z as i64));
            if selected(o.zone, part) {
                nav_drop += 1;
                false
            } else {
                true
            }
        });
    }

    // ---- профили игроков
    let hub = crate::hub();
    let mut profiles: Vec<(String, PathBuf, Value)> = Vec::new();
    if let Ok(rd) = std::fs::read_dir(&o.players) {
        let mut ps: Vec<PathBuf> = rd.flatten().map(|e| e.path()).filter(|p| p.extension().is_some_and(|x| x == "json")).collect();
        ps.sort();
        for p in ps {
            let Some(mut v) = read_json(&p) else { continue };
            let name = p.file_stem().map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
            let mut hit = false;
            let mut mark = |node: &mut Value, label: &str, acc: &mut BTreeMap<usize, PlanetAcc>| {
                if node["world"].as_u64() != Some(crate::SPACE as u64) {
                    return;
                }
                let Some((x, y, z)) = xyz(node) else { return };
                let Some((rank, part)) = locate(x, y, z) else { return };
                acc.entry(rank).or_default().lines.push(format!("    игрок {name}: {label} ({} {} {}){}", x as i64, y as i64, z as i64, if selected(o.zone, part) { " → хаб" } else { "" }));
                if selected(o.zone, part) {
                    node["world"] = hub.0.into();
                    node["x"] = hub.1.into();
                    node["y"] = hub.2.into();
                    node["z"] = hub.3.into();
                    node["yaw"] = (hub.4 as f64).into();
                    if label == "позиция" {
                        node["pitch"] = 0.0.into();
                    }
                    hit = true;
                }
            };
            mark(&mut v, "позиция", &mut acc);
            if v["back"].is_object() {
                let mut b = v["back"].take();
                mark(&mut b, "точка возврата back", &mut acc);
                v["back"] = b;
            }
            if hit {
                profiles.push((name, p, v));
            }
        }
    }

    // ---- отчёт по планетам
    let mut tot_files = 0;
    for (rank, b) in planets.iter().enumerate() {
        let Some(a) = acc.get(&rank) else { continue };
        say(format!("{} (ранг {rank}, r={}, A={}):", b.name, b.r, b.amp));
        say(format!("  кубов в зоне тела (s ≤ {}): {} файлов, {} байт; в поясе до входа (s ≤ 300): {} файлов, {} байт", b.amp + 13, a.files_body, a.bytes_body, a.files_belt, a.bytes_belt));
        say(format!("  из них отличаются от старого генератора: {} кубов, {} блоков (остальные тронуты случайно){}", a.differ_cubes, a.differ_blocks, if a.unreadable > 0 { format!(", не читаются: {}", a.unreadable) } else { String::new() }));
        if let Some(n) = placed_in.get(&rank) {
            say(format!("  поставленных блоков (placed.bin): {n}"));
        }
        for l in &a.lines {
            say(l.clone());
        }
        tot_files += a.move_files.len();
    }
    if acc.is_empty() && placed_in.is_empty() {
        say("В зоне ничего нет.".into());
    }
    say(format!(
        "ИТОГО к переносу: кубов {tot_files}; записей сундуков/looted {chest_drop}; печей {furn_drop}; поставленных блоков {placed_drop}; кораблей в ангар {ships_hangar}, удалить {ships_del}; точек навигации {nav_drop}; профилей {}",
        profiles.len()
    ));

    let mut moved = 0;
    if o.apply {
        // свой подпапкой на прогон: прежние копии и кубы не перезаписываются
        std::fs::create_dir_all(&rm).map_err(|e| format!("не создать {}: {e}", rm.display()))?;
        let stamp = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
        let run = (0..)
            .map(|k| if k == 0 { format!("run-{stamp}") } else { format!("run-{stamp}-{k}") })
            .find(|n| !rm.join(n).exists())
            .unwrap();
        let rd = rm.join(&run);
        std::fs::create_dir_all(&rd).map_err(|e| format!("не создать {}: {e}", rd.display()))?;
        // MANIFEST.txt: заголовок прогона, затем строка сразу после каждой копии/переноса (оборвётся — всё сделанное записано)
        let mut mf = std::fs::OpenOptions::new().create(true).append(true).open(rm.join("MANIFEST.txt")).map_err(|e| format!("MANIFEST.txt: {e}"))?;
        let mut note = |line: String| -> Result<(), String> {
            mf.write_all(format!("{line}\n").as_bytes()).and_then(|_| mf.sync_data()).map_err(|e| format!("MANIFEST.txt: {e}"))
        };
        note(format!("# planets-v3: прогон {run}, перенос из {} (зона {:?})", o.dir.display(), o.zone))?;
        note("# строки ниже: файл в архиве -> куда вернуть (вернуть прогон — его строки снизу вверх)".to_string())?;
        // копии правимых файлов (до правки)
        let mut backup = |src: &Path, rel: &str| -> Result<(), String> {
            if !src.exists() {
                return Ok(());
            }
            let to = rd.join(rel);
            if let Some(p) = to.parent() {
                std::fs::create_dir_all(p).map_err(|e| e.to_string())?;
            }
            std::fs::copy(src, &to).map_err(|e| format!("копия {}: {e}", src.display()))?;
            note(format!("{run}/{rel} -> {}", src.display()))
        };
        if chest_drop > 0 {
            backup(&chests_path, "chests.json")?;
            write_atomic(&chests_path, &serde_json::to_vec_pretty(chests.as_ref().unwrap()).unwrap()).map_err(|e| e.to_string())?;
        }
        if furn_drop > 0 {
            backup(&furn_path, "furnaces.json")?;
            write_atomic(&furn_path, &serde_json::to_vec_pretty(furn.as_ref().unwrap()).unwrap()).map_err(|e| e.to_string())?;
        }
        if placed_drop > 0 {
            backup(&placed_path, "placed.bin")?;
            write_atomic(&placed_path, &placed_keep).map_err(|e| e.to_string())?;
        }
        if ships_hangar + ships_del > 0 {
            backup(&ships_path, "ships.json")?;
            write_atomic(&ships_path, &serde_json::to_vec_pretty(ships.as_ref().unwrap()).unwrap()).map_err(|e| e.to_string())?;
        }
        if nav_drop > 0 {
            backup(&o.navpoints, "navpoints.json")?;
            write_atomic(&o.navpoints, &serde_json::to_vec_pretty(navs.as_ref().unwrap()).unwrap()).map_err(|e| e.to_string())?;
        }
        for (name, path, v) in &profiles {
            backup(path, &format!("players/{name}.json"))?;
            write_atomic(path, &serde_json::to_vec_pretty(v).unwrap()).map_err(|e| e.to_string())?;
        }
        drop(backup);
        // кубы — переносом (после правок записей: оборвётся посередине — кубы на месте, повтор доведёт)
        let files: Vec<PathBuf> = acc.values().flat_map(|a| a.move_files.iter().cloned()).collect();
        moved = move_cubes(&files, &rd, &run, &mut note)?;
        drop(note);
        std::fs::write(o.dir.join(MARKER), format!("planets-v3 перенос применён, кубов перенесено {moved}\n")).map_err(|e| e.to_string())?;
        say(format!("ПРИМЕНЕНО: кубов перенесено {moved} в {}; метка {MARKER} поставлена. Вернуть — переложить файлы обратно по MANIFEST.txt.", rd.display()));
    } else {
        say("Это только отчёт. Применить: добавь --apply (сервер остановить, копию мира сделать заранее).".into());
    }
    let report = out.join("\n") + "\n";
    if let Err(e) = std::fs::write(o.dir.join(REPORT), &report) {
        eprintln!("отчёт не записан: {e}");
    }
    Ok(Outcome { report, moved_cubes: moved })
}

/// Запуск из main: печатает отчёт.
pub fn cli(args: &[String]) -> i32 {
    match opts_from_args(args).and_then(|o| run(&o)) {
        Ok(out) => {
            print!("{}", out.report);
            0
        }
        Err(e) => {
            eprintln!("planets-v3-migrate: {e}");
            2
        }
    }
}

/// При старте сервера: метки нет, а в папке космоса есть кубы в зоне входа — предупреждение (сервер стартует).
pub fn startup_warning(dir: &Path) {
    if dir.join(MARKER).exists() {
        return;
    }
    let Ok(rd) = std::fs::read_dir(dir) else { return };
    let n = rd
        .flatten()
        .filter(|e| {
            let name = e.file_name().to_string_lossy().to_string();
            let Some(mid) = name.strip_prefix("c.").and_then(|n| n.strip_suffix(".bin")) else { return false };
            let nums: Vec<i32> = mid.split('.').filter_map(|v| v.parse().ok()).collect();
            nums.len() == 3 && locate_cube(nums[0], nums[1], nums[2]).is_some()
        })
        .count();
    if n > 0 {
        println!(
            "ВНИМАНИЕ: в {} {n} кубов в зоне старых планет (s ≤ 300), метки {MARKER} нет. Они недосягаемы; игроков внутри моделей страховка отправит в хаб. \
             Перенос: mc189-server --planets-v3-migrate {} (без --apply — отчёт)",
            dir.display(),
            dir.display()
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::{write::ZlibEncoder, Compression};
    use std::io::Write;

    fn tmp(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("mc189-v3mig-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    fn write_cube(dir: &Path, c: (i32, i32, i32), blocks: &[u16]) {
        let mut raw = Vec::new();
        for b in blocks {
            raw.extend_from_slice(&b.to_le_bytes());
        }
        let mut e = ZlibEncoder::new(Vec::new(), Compression::default());
        e.write_all(&raw).unwrap();
        std::fs::write(dir.join(format!("c.{}.{}.{}.bin", c.0, c.1, c.2)), e.finish().unwrap()).unwrap();
    }

    fn snapshot(dir: &Path) -> BTreeMap<String, Vec<u8>> {
        let mut m = BTreeMap::new();
        fn walk(base: &Path, p: &Path, m: &mut BTreeMap<String, Vec<u8>>) {
            for e in std::fs::read_dir(p).unwrap().flatten() {
                if e.path().is_dir() {
                    walk(base, &e.path(), m);
                } else if e.file_name() == LOCK {
                    // замок: в Windows занятый файл не читается; содержимого у него нет
                    m.insert(e.path().strip_prefix(base).unwrap().to_string_lossy().replace('\\', "/"), Vec::new());
                } else {
                    m.insert(e.path().strip_prefix(base).unwrap().to_string_lossy().replace('\\', "/"), std::fs::read(e.path()).unwrap());
                }
            }
        }
        walk(dir, dir, &mut m);
        m
    }

    /// Мир на временной папке: построено на Гее (тело и пояс), вне зоны, у базы.
    #[test]
    fn dry_run_then_apply_and_revert() {
        let root = tmp("a");
        let dir = root.join("world_space");
        std::fs::create_dir_all(&dir).unwrap();
        let g = space::planets().next().unwrap();
        // тело: поверхность Геи сверху (s ≈ 20), пояс: s ≈ 200, вне: s ≈ 600, у базы
        let top = g.y + g.r;
        let (cx, cz) = (g.x >> 4, g.z >> 4);
        let body_c = (cx, (top + 5) >> 4, cz);
        let belt_c = (cx, (top + 200) >> 4, cz);
        let far_c = (cx, (top + 700) >> 4, cz);
        let base_c = (0, 4, 0);
        let (cube_at, _) = (|c: (i32, i32, i32)| space_legacy::legacy_gen(c.0, c.1, c.2), ());
        // «как у генератора» + пара поставленных блоков
        let mut b1 = cube_at(body_c).unwrap_or_else(|| vec![0; 4096]);
        b1[100] = 98 << 4; // постройка
        b1[101] = 98 << 4;
        write_cube(&dir, body_c, &b1);
        let b2 = vec![5 << 4; 4096]; // целиком другое
        write_cube(&dir, belt_c, &b2);
        write_cube(&dir, far_c, &vec![1 << 4; 4096]);
        write_cube(&dir, base_c, &vec![1 << 4; 4096]);
        let (bx, by, bz) = (body_c.0 * 16 + 3, body_c.1 * 16 + 4, body_c.2 * 16 + 5);
        let chests = serde_json::json!({"version": 1, "chests": [
            {"x": bx, "y": by, "z": bz, "slots": [[0, 1, 5, 0, 3]]},
            {"x": 5, "y": 65, "z": 5, "slots": [[0, 1, 5, 0, 3]]}], "looted": [[bx, by, bz], [7, 65, 7]]});
        std::fs::write(dir.join("chests.json"), serde_json::to_vec_pretty(&chests).unwrap()).unwrap();
        std::fs::write(dir.join("chests.json.bak"), b"{}").unwrap();
        std::fs::write(dir.join("furnaces.json"), serde_json::to_vec_pretty(&serde_json::json!({"furnaces": [
            {"x": bx + 1, "y": by, "z": bz, "in": [1, 1, 0, 1], "fuel": null, "out": null}, {"x": 9, "y": 65, "z": 9, "in": [1, 1, 0, 1]}]})).unwrap()).unwrap();
        let mut pl = Vec::new();
        for (x, y, z) in [(bx, by, bz), (3, 65, 3)] {
            for v in [x, y, z] {
                pl.extend_from_slice(&v.to_le_bytes());
            }
        }
        std::fs::write(dir.join("placed.bin"), &pl).unwrap();
        let ship = |id: i64, owner: Option<&str>, x: f64, y: f64, z: f64| serde_json::json!({"id": id, "kind": "corabll", "x": x, "y": y, "z": z, "q": [0,0,0,1], "owner": owner, "state": "world"});
        std::fs::write(dir.join("ships.json"), serde_json::to_vec_pretty(&serde_json::json!({"next": 9, "ships": [
            ship(1, Some("vasya"), bx as f64, by as f64 + 30.0, bz as f64), ship(2, None, bx as f64, by as f64 + 31.0, bz as f64), ship(3, Some("petya"), 0.0, 70.0, 0.0)]})).unwrap()).unwrap();
        let np = |id: &str, x: i64, y: i64, z: i64| serde_json::json!({"id": id, "title": id, "world": 1, "x": x, "y": y, "z": z, "radius": 0.0, "color": "FFFFFF", "kind": 4, "info": ""});
        let navp = root.join("navpoints.json");
        std::fs::write(&navp, serde_json::to_vec_pretty(&serde_json::json!([np("planet0", g.x as i64, g.y as i64, g.z as i64), np("station", bx as i64, by as i64 + 50, bz as i64), np("home", 1, 65, 1)])).unwrap()).unwrap();
        let players = root.join("players");
        std::fs::create_dir_all(&players).unwrap();
        let prof = |x: f64, y: f64, z: f64, back: Option<(f64, f64, f64)>| {
            let mut v = serde_json::json!({"name": "p", "world": 1, "x": x, "y": y, "z": z, "yaw": 0.0, "pitch": 0.0, "gamemode": 0, "credits": 5, "health": 20.0, "inventory": {}});
            if let Some(b) = back {
                v["back"] = serde_json::json!({"world": 1, "x": b.0, "y": b.1, "z": b.2, "yaw": 0.0, "pitch": 0.0, "gamemode": 0, "health": 20.0, "inventory": {}});
            }
            serde_json::to_vec_pretty(&v).unwrap()
        };
        std::fs::write(players.join("onplanet.json"), prof(bx as f64, by as f64 + 1.0, bz as f64, None)).unwrap();
        std::fs::write(players.join("backonly.json"), prof(0.5, 65.0, 0.5, Some((bx as f64, by as f64, bz as f64)))).unwrap();
        std::fs::write(players.join("fine.json"), prof(0.5, 65.0, 0.5, None)).unwrap();

        let o = Opts { dir: dir.clone(), zone: Zone::Entry, apply: false, players: players.clone(), navpoints: navp.clone(), server_addr: None };
        let before = snapshot(&root);
        let r = run(&o).unwrap();
        // отчёт без --apply — ничего не менял, кроме файла отчёта
        let mut after = snapshot(&root);
        assert!(after.remove("world_space/planets-v3-report.txt").is_some());
        assert_eq!(before, after);
        assert!(r.report.contains("Гея"), "{}", r.report);
        assert!(r.report.contains("в зоне тела") && r.report.contains("1 файлов, 32 байт"), "{}", r.report);
        assert!(r.report.contains("отличаются от старого генератора: 2 кубов"), "{}", r.report);
        assert!(r.report.contains("корабль #1") && r.report.contains("→ ангар владельца vasya") && r.report.contains("корабль #2") && r.report.contains("без владельца → удалить"), "{}", r.report);
        assert!(r.report.contains("игрок onplanet") && r.report.contains("игрок backonly: точка возврата back") && !r.report.contains("fine"), "{}", r.report);
        assert!(r.report.contains("точка «station»") && !r.report.contains("точка «home»") && !r.report.contains("точка «planet0»"), "{}", r.report);
        assert!(r.report.contains("ИТОГО к переносу: кубов 2; записей сундуков/looted 2; печей 1; поставленных блоков 1; кораблей в ангар 1, удалить 1; точек навигации 1; профилей 2"), "{}", r.report);

        // --zone body: пояс остаётся
        let ob = Opts { zone: Zone::Body, ..Opts { dir: dir.clone(), zone: Zone::Body, apply: false, players: players.clone(), navpoints: navp.clone(), server_addr: None } };
        assert!(run(&ob).unwrap().report.contains("ИТОГО к переносу: кубов 1;"));

        // --apply
        let oa = Opts { apply: true, ..Opts { dir: dir.clone(), zone: Zone::Entry, apply: true, players: players.clone(), navpoints: navp.clone(), server_addr: None } };
        let before_apply = snapshot(&root);
        let r = run(&oa).unwrap();
        assert_eq!(r.moved_cubes, 2);
        let rm = removed_dir(&dir);
        assert!(!dir.join(format!("c.{}.{}.{}.bin", body_c.0, body_c.1, body_c.2)).exists());
        assert!(dir.join(format!("c.{}.{}.{}.bin", far_c.0, far_c.1, far_c.2)).exists());
        assert!(dir.join(format!("c.{}.{}.{}.bin", base_c.0, base_c.1, base_c.2)).exists());
        let runs: Vec<PathBuf> = std::fs::read_dir(&rm).unwrap().flatten().map(|e| e.path()).filter(|p| p.is_dir()).collect();
        assert_eq!(runs.len(), 1);
        assert!(runs[0].join("cubes").join(format!("c.{}.{}.{}.bin", body_c.0, body_c.1, body_c.2)).exists() && rm.join("MANIFEST.txt").exists());
        assert!(dir.join(MARKER).exists());
        let ch = read_json(&dir.join("chests.json")).unwrap();
        assert_eq!(ch["chests"].as_array().unwrap().len(), 1);
        assert_eq!(ch["looted"].as_array().unwrap().len(), 1);
        assert_eq!(read_json(&dir.join("furnaces.json")).unwrap()["furnaces"].as_array().unwrap().len(), 1);
        assert_eq!(std::fs::read(dir.join("placed.bin")).unwrap().len(), 12);
        let sh = read_json(&dir.join("ships.json")).unwrap();
        let ships = sh["ships"].as_array().unwrap();
        assert_eq!(ships.len(), 2);
        assert_eq!(ships.iter().find(|s| s["id"] == 1).unwrap()["state"], "hangar");
        assert_eq!(ships.iter().find(|s| s["id"] == 3).unwrap()["state"], "world");
        let nv = read_json(&navp).unwrap();
        assert_eq!(nv.as_array().unwrap().len(), 2);
        let hub = crate::hub();
        let pr = read_json(&players.join("onplanet.json")).unwrap();
        assert_eq!((pr["world"].as_u64().unwrap() as usize, pr["x"].as_f64().unwrap()), (hub.0, hub.1));
        assert_eq!(read_json(&players.join("backonly.json")).unwrap()["back"]["x"].as_f64().unwrap(), hub.1);
        assert_eq!(read_json(&players.join("backonly.json")).unwrap()["x"].as_f64().unwrap(), 0.5);
        // повтор — ничего к переносу
        assert!(run(&oa).unwrap().report.contains("В зоне ничего нет"));

        // откат: всё из папки переноса — на прежние места по MANIFEST.txt (снизу вверх)
        restore(&rm, None);
        std::fs::remove_file(dir.join(MARKER)).unwrap();
        let mut now = snapshot(&root);
        let mut want = before_apply;
        for m in [&mut now, &mut want] {
            m.retain(|k, _| !k.contains("_planets_v2_removed") && !k.ends_with("planets-v3-report.txt") && !k.ends_with(LOCK));
        }
        assert_eq!(want, now, "после отката мир не совпал с прежним");
        let _ = std::fs::remove_dir_all(&root);
    }

    /// Откат по MANIFEST.txt: строки прогона run (или всех) снизу вверх — копия из архива на место.
    fn restore(rm: &Path, run: Option<&str>) {
        let mf = std::fs::read_to_string(rm.join("MANIFEST.txt")).unwrap();
        let lines: Vec<&str> = mf.lines().filter(|l| !l.starts_with('#') && l.contains(" -> ")).filter(|l| run.is_none_or(|r| l.starts_with(&format!("{r}/")))).collect();
        assert!(!lines.is_empty());
        for l in lines.iter().rev() {
            let (rel, to) = l.split_once(" -> ").unwrap();
            std::fs::copy(rm.join(rel), to).unwrap();
        }
    }

    /// Мир с одним кубом тела Геи и сундуком в поясе — для повторных прогонов.
    fn small_world(name: &str) -> (PathBuf, PathBuf, Opts, (i32, i32, i32), (i32, i32, i32)) {
        let root = tmp(name);
        let dir = root.join("world_space");
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::create_dir_all(root.join("players")).unwrap();
        let g = space::planets().next().unwrap();
        let top = g.y + g.r;
        let body_c = (g.x >> 4, (top + 5) >> 4, g.z >> 4);
        let (bx, by, bz) = (g.x, top + 200, g.z);
        write_cube(&dir, body_c, &vec![5 << 4; 4096]);
        let o = Opts { dir: dir.clone(), zone: Zone::Body, apply: true, players: root.join("players"), navpoints: root.join("navpoints.json"), server_addr: None };
        (root, dir, o, body_c, (bx, by, bz))
    }

    /// Два прогона (body, потом entry), между ними куб с тем же именем записан снова и сундуки менялись: обе копии
    /// куба целы (каждый прогон — своя подпапка), откат последнего прогона возвращает состояние перед ним, а не перед первым.
    #[test]
    fn two_runs_keep_both_copies_and_restore_last() {
        let (root, dir, mut o, body_c, (bx, by, bz)) = small_world("runs");
        let rm = removed_dir(&dir);
        let cube = dir.join(format!("c.{}.{}.{}.bin", body_c.0, body_c.1, body_c.2));
        let first = std::fs::read(&cube).unwrap();
        assert_eq!(run(&o).unwrap().moved_cubes, 1);
        // неделю играли: сундук в поясе, куб тела снова записан (по ошибке старым сервером)
        let chests = serde_json::json!({"version": 1, "chests": [{"x": bx, "y": by, "z": bz, "slots": [[0, 1, 5, 0, 3]]}, {"x": 5, "y": 65, "z": 5, "slots": []}], "looted": []});
        std::fs::write(dir.join("chests.json"), serde_json::to_vec_pretty(&chests).unwrap()).unwrap();
        write_cube(&dir, body_c, &vec![7 << 4; 4096]);
        let second = std::fs::read(&cube).unwrap();
        assert_ne!(first, second);
        let before_second = snapshot(&root);
        o.zone = Zone::Entry;
        assert_eq!(run(&o).unwrap().moved_cubes, 1);
        let mut copies: Vec<Vec<u8>> = std::fs::read_dir(&rm)
            .unwrap()
            .flatten()
            .map(|e| e.path().join("cubes").join(cube.file_name().unwrap()))
            .filter(|p| p.exists())
            .map(|p| std::fs::read(p).unwrap())
            .collect();
        copies.sort();
        let mut want = vec![first, second];
        want.sort();
        assert_eq!(copies, want, "обе копии куба в архиве");
        assert_eq!(read_json(&dir.join("chests.json")).unwrap()["chests"].as_array().unwrap().len(), 1);
        // откат только второго прогона
        let mf = std::fs::read_to_string(rm.join("MANIFEST.txt")).unwrap();
        let last = mf.lines().filter(|l| !l.starts_with('#')).last().unwrap().split('/').next().unwrap().to_string();
        restore(&rm, Some(&last));
        std::fs::remove_file(dir.join(MARKER)).unwrap();
        std::fs::write(dir.join(MARKER), b"").unwrap();
        let clean = |m: &mut BTreeMap<String, Vec<u8>>| m.retain(|k, _| !k.contains("_planets_v2_removed") && !k.ends_with("planets-v3-report.txt") && !k.ends_with(LOCK) && !k.ends_with(MARKER));
        let (mut a, mut b) = (snapshot(&root), before_second);
        clean(&mut a);
        clean(&mut b);
        assert_eq!(a, b, "откат второго прогона — состояние перед ним");
        let _ = std::fs::remove_dir_all(&root);
    }

    /// Сбой посреди переноса кубов: всё, что уже перенесено, — в MANIFEST (строка сразу после переноса); имя, уже
    /// лежащее в архиве прогона, не перезаписывается.
    #[test]
    fn failure_midway_keeps_manifest_of_done_moves() {
        let root = tmp("fail");
        let rd = root.join("rm").join("run-1");
        let (a, b, c) = (root.join("c.1.2.3.bin"), root.join("c.9.9.9.bin"), root.join("c.4.5.6.bin"));
        std::fs::write(&a, b"A").unwrap();
        std::fs::write(&c, b"C").unwrap();
        let mut lines: Vec<String> = Vec::new();
        // второй файл пропал (диск, права) — ошибка; первый уже перенесён и записан
        let e = move_cubes(&[a.clone(), b.clone(), c.clone()], &rd, "run-1", &mut |l| {
            lines.push(l);
            Ok(())
        })
        .err()
        .expect("ошибка");
        assert!(e.contains("c.9.9.9.bin"), "{e}");
        assert_eq!(lines, vec![format!("run-1/cubes/c.1.2.3.bin -> {}", a.display())]);
        assert!(!a.exists() && rd.join("cubes/c.1.2.3.bin").exists() && c.exists());
        // тот же файл ещё раз в тот же прогон — отказ, копия цела
        std::fs::write(&a, b"A2").unwrap();
        let e = move_cubes(&[a.clone()], &rd, "run-1", &mut |_| Ok(())).err().expect("отказ");
        assert!(e.contains("уже есть"), "{e}");
        assert_eq!(std::fs::read(rd.join("cubes/c.1.2.3.bin")).unwrap(), b"A");
        let _ = std::fs::remove_dir_all(&root);
    }

    /// --apply при работающем сервере: замок папки занят — отказ, ничего не тронуто; порт отвечает — отказ.
    #[test]
    fn apply_refuses_while_server_holds_world() {
        let (root, dir, mut o, _, _) = small_world("lock");
        let held = lock_world(&dir).unwrap().expect("замок взят");
        let before = snapshot(&root);
        let e = run(&o).err().expect("отказ");
        assert!(e.contains("держит запущенный сервер"), "{e}");
        assert_eq!(snapshot(&root), before);
        // без --apply — отчёт можно и при работающем сервере
        o.apply = false;
        assert!(run(&o).is_ok());
        o.apply = true;
        drop(held);
        // порт отвечает
        let l = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        o.server_addr = Some(format!("0.0.0.0:{}", l.local_addr().unwrap().port()));
        let e = run(&o).err().expect("отказ");
        assert!(e.contains("сервер отвечает"), "{e}");
        drop(l);
        // никого — применяется; замок после прогона свободен (сервер сможет стартовать)
        o.server_addr = Some("127.0.0.1:1".into());
        assert_eq!(run(&o).unwrap().moved_cubes, 1);
        assert!(lock_world(&dir).unwrap().is_some());
        assert!(!port_answers("мусор") && !port_answers(""));
        let _ = std::fs::remove_dir_all(&root);
    }

    /// Папка мира: `w` и `w/` — одно и то же (космос рядом); папка без `_space` — ошибка, а не Земля вместо космоса.
    #[test]
    fn space_dir_resolves_only_space_worlds() {
        let root = tmp("dirs");
        std::fs::create_dir_all(root.join("w_space")).unwrap();
        std::fs::create_dir_all(root.join("w")).unwrap();
        std::fs::create_dir_all(root.join("lone")).unwrap();
        let w = root.join("w").to_string_lossy().to_string();
        let want = PathBuf::from(format!("{w}_space"));
        assert_eq!(space_dir(&w).unwrap(), want);
        assert_eq!(space_dir(&format!("{w}/")).unwrap(), want);
        assert_eq!(space_dir(&format!("{w}\\")).unwrap(), want);
        assert_eq!(space_dir(&format!("{w}_space/")).unwrap(), want);
        assert!(space_dir(&root.join("lone").to_string_lossy()).is_err());
        assert!(space_dir(&format!("{}/", root.join("lone").to_string_lossy())).is_err());
        assert!(space_dir("/").is_err() && space_dir("").is_err());
        // из аргументов
        let args: Vec<String> = ["x", "--planets-v3-migrate", &format!("{w}/")].iter().map(|s| s.to_string()).collect();
        assert_eq!(opts_from_args(&args).unwrap().dir, want);
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn zones_are_nested_and_cubes_match_blocks() {
        for b in space::planets() {
            let top = b.y + b.r;
            let at = |dy: i32| locate((b.x) as f64 + 0.5, (top + dy) as f64 + 0.5, b.z as f64 + 0.5);
            assert_eq!(at(0).map(|x| x.1), Some(Part::Body));
            assert_eq!(at(b.amp + 5).map(|x| x.1), Some(Part::Body));
            assert_eq!(at(200).map(|x| x.1), Some(Part::Belt));
            assert_eq!(at(320), None);
            assert_eq!(locate_cube(b.x >> 4, (top + 200) >> 4, b.z >> 4).map(|x| x.1), Some(Part::Belt));
        }
        assert_eq!(locate(0.5, 65.5, 0.5), None);
        assert_eq!(locate(f64::NAN, 0.0, 0.0), None);
    }
}
