//! Установка и запуск 26.4.1 — как launcher/src/install.rs Cadance 1.8.9 (ветка pc/launcher-tauri): Java, библиотеки,
//! ресурсы со штампом проверенных файлов (docs/FAST-START.md З3), прогресс со скоростью, починка, команда запуска.
//! Окна здесь нет: всё отдаётся функциями (окно — пакет W2-launcher-ui).
use serde_json::Value;
use std::collections::VecDeque;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

pub type Res<T> = Result<T, String>;
pub const VERSION: &str = "26.4.1";
const MANIFEST: &str = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
const JAVA_ALL: &str =
    "https://launchermeta.mojang.com/v1/products/java-runtime/2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json";
/// Java для 26.4.1
pub const JAVA_MAJOR: u32 = 25;
/// Класс агента в manifest загрузчика: без него -javaagent не дал бы Java запуститься.
const PREMAIN: &str = "Premain-Class: honoka.loader26.Agent";
/// Библиотеки загрузчика рядом с ним (Class-Path: lib/…).
const LOADER_LIBS: [&str; 2] = ["asm-9.8.jar", "asm-tree-9.8.jar"];

#[derive(Default)]
pub struct Progress {
    pub status: String,
    pub done: usize,
    pub total: usize,
    pub log: Vec<String>,
}

pub type Shared = Arc<Mutex<Progress>>;

fn status(p: &Shared, s: impl Into<String>) {
    let s = s.into();
    eprintln!("{s}");
    let mut g = p.lock().unwrap();
    g.log.push(s.clone());
    g.status = s;
    g.done = 0;
    g.total = 0;
}

/// Строка в журнал лаунчера (в отчёт), строку состояния не трогает.
pub fn log(p: &Shared, s: impl Into<String>) {
    let s = s.into();
    eprintln!("{s}");
    p.lock().unwrap().log.push(s);
}

pub fn agent() -> ureq::Agent {
    static A: std::sync::OnceLock<ureq::Agent> = std::sync::OnceLock::new();
    A.get_or_init(|| {
        let sec = std::time::Duration::from_secs;
        let b = ureq::AgentBuilder::new()
            .timeout_connect(sec(15))
            .timeout_read(sec(60));
        match tls() {
            Ok(t) => b.tls_config(Arc::new(t)).build(),
            Err(_) => b.build(),
        }
    })
    .clone()
}

fn tls() -> Result<rustls::ClientConfig, rustls::Error> {
    let mut roots = rustls::RootCertStore {
        roots: webpki_roots::TLS_SERVER_ROOTS.to_vec(),
    };
    roots.add_parsable_certificates(rustls_native_certs::load_native_certs().certs);
    Ok(rustls::ClientConfig::builder_with_provider(Arc::new(
        rustls::crypto::ring::default_provider(),
    ))
    .with_safe_default_protocol_versions()?
    .with_root_certificates(roots)
    .with_no_client_auth())
}

/// Тот же файл на другом адресе Mojang: у части игроков один из них не открывается.
fn mirror(url: &str) -> Option<String> {
    const A: &str = "https://launchermeta.mojang.com/";
    const B: &str = "https://piston-meta.mojang.com/";
    url.strip_prefix(A)
        .map(|r| format!("{B}{r}"))
        .or_else(|| url.strip_prefix(B).map(|r| format!("{A}{r}")))
}

/// Ошибка сети словами: причина впереди (строка в окне короткая), адрес и подробности — следом, для журнала.
fn net_error(url: &str, e: &str) -> String {
    let l = e.to_lowercase();
    let why = if l.contains("certificate") {
        "проверь дату на ПК и антивирус"
    } else if l.contains("dns") {
        "сайт Mojang не найден (DNS)"
    } else if l.contains("status code") {
        "сервер не отдал файл"
    } else {
        "нет связи, попробуй VPN"
    };
    format!("{why} — {e} — {url}")
}

fn get_json(url: &str) -> Res<Value> {
    get_json_from(
        &[Some(url.to_string()), mirror(url)]
            .into_iter()
            .flatten()
            .collect::<Vec<_>>(),
    )
}

/// Адреса по очереди, три круга.
fn get_json_from(urls: &[String]) -> Res<Value> {
    let mut first = None;
    for i in 0..3u64 {
        std::thread::sleep(std::time::Duration::from_millis(700 * i));
        for url in urls {
            let r = agent()
                .get(url)
                .call()
                .map_err(|e| e.to_string())
                .and_then(|r| r.into_json().map_err(|e| e.to_string()));
            match r {
                Ok(v) => return Ok(v),
                Err(e) => {
                    first.get_or_insert(net_error(url, &e));
                }
            }
        }
    }
    Err(first.unwrap_or_default())
}

fn sha1_file(path: &Path) -> Option<String> {
    let mut f = std::fs::File::open(path).ok()?;
    let mut h = sha1_smol::Sha1::new();
    let mut buf = vec![0u8; 1 << 20];
    loop {
        let n = f.read(&mut buf).ok()?;
        if n == 0 {
            break;
        }
        h.update(&buf[..n]);
    }
    Some(h.digest().to_string())
}

// ---------- штамп проверенных файлов (docs/FAST-START.md З3) ----------
//
// Файл ресурсов, прошедший полную sha1, записывается в штамп (размер, время изменения, ожидаемая sha1, когда проверен).
// Пока размер и время те же, а sha1 в описании Mojang та же, при запуске файл не читается; полная проверка таких файлов —
// фоном после запуска игры (`Installed::verify`) или сразу, если установка упала. Старше суток или «из будущего» — проверка
// сразу. Только данные (ресурсы и их индекс): код — client.jar, библиотеки, Java — полной sha1 каждый запуск.

const STAMP_FILE: &str = "verified-v1.txt";
/// старше — полная проверка при запуске, без доверия штампу
const STAMP_MAX_AGE: u64 = 24 * 3600;
/// «когда проверен» позже текущего времени больше чем на это — штамп не годится
const STAMP_FUTURE_SLACK: u64 = 300;
/// данные меньше — по размеру, больше — по sha1
const SMALL: u64 = 64 * 1024;

type StampMap = std::collections::HashMap<String, (u64, u128, String, u64)>;

#[derive(Default)]
struct Stamps {
    root: PathBuf,
    /// ключ — путь от корня через «/»: (размер, время изменения мс, sha1, когда проверен — с от 1970)
    map: StampMap,
    touched: std::collections::HashSet<String>,
    removed: std::collections::HashSet<String>,
    /// приняты по штампу — проверить полностью после запуска
    later: Vec<(PathBuf, String)>,
}

static STAMPS: Mutex<Option<Stamps>> = Mutex::new(None);

fn now_secs() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

/// Проверка в момент `at` ещё годится в момент `now`: не старше суток и не из будущего.
fn stamp_fresh(at: u64, now: u64) -> bool {
    at <= now + STAMP_FUTURE_SLACK && now.saturating_sub(at) < STAMP_MAX_AGE
}

fn mtime_ms(m: &std::fs::Metadata) -> u128 {
    m.modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_millis())
        .unwrap_or(0)
}

fn stamp_key(root: &Path, path: &Path) -> Option<String> {
    Some(path.strip_prefix(root).ok()?.to_string_lossy().replace('\\', "/"))
}

fn stamps_parse(t: &str) -> StampMap {
    let mut m = StampMap::new();
    for l in t.lines() {
        let f: Vec<&str> = l.splitn(5, '\t').collect();
        if f.len() != 5 {
            continue;
        }
        if let (Ok(sz), Ok(mt), Ok(at)) = (f[0].parse(), f[1].parse(), f[3].parse()) {
            m.insert(f[4].to_string(), (sz, mt, f[2].to_string(), at));
        }
    }
    m
}

fn stamps_load(root: &Path) {
    let map = std::fs::read_to_string(root.join(STAMP_FILE))
        .map(|t| stamps_parse(&t))
        .unwrap_or_default();
    *STAMPS.lock().unwrap() = Some(Stamps {
        root: root.to_path_buf(),
        map,
        ..Default::default()
    });
}

/// Записать штамп, если менялся: свежий файл с диска + свои изменения (чужие удаления не воскрешаем).
fn stamps_save() {
    static TMP: AtomicUsize = AtomicUsize::new(0);
    let mut g = STAMPS.lock().unwrap();
    let Some(s) = g
        .as_mut()
        .filter(|s| !s.touched.is_empty() || !s.removed.is_empty())
    else {
        return;
    };
    let f = s.root.join(STAMP_FILE);
    let mut disk = std::fs::read_to_string(&f)
        .map(|t| stamps_parse(&t))
        .unwrap_or_default();
    for k in &s.touched {
        if let Some(v) = s.map.get(k) {
            disk.insert(k.clone(), v.clone());
        }
    }
    for k in &s.removed {
        disk.remove(k);
    }
    let mut out = String::new();
    for (k, (sz, mt, h, at)) in &disk {
        out.push_str(&format!("{sz}\t{mt}\t{h}\t{at}\t{k}\n"));
    }
    let _ = std::fs::create_dir_all(&s.root);
    let tmp = s.root.join(format!(
        "{STAMP_FILE}.{}-{}.part",
        std::process::id(),
        TMP.fetch_add(1, Ordering::Relaxed)
    ));
    if std::fs::write(&tmp, out).is_ok() && std::fs::rename(&tmp, &f).is_ok() {
        s.touched.clear();
        s.removed.clear();
        s.map = disk;
    } else {
        let _ = std::fs::remove_file(&tmp);
    }
}

/// Файл прошёл полную sha1 — в штамп.
fn stamp_ok(path: &Path, sha1: &str) {
    let Ok(m) = std::fs::metadata(path) else { return };
    let mut g = STAMPS.lock().unwrap();
    let Some(s) = g.as_mut() else { return };
    let Some(k) = stamp_key(&s.root, path) else { return };
    s.map
        .insert(k.clone(), (m.len(), mtime_ms(&m), sha1.to_string(), now_secs()));
    s.removed.remove(&k);
    s.touched.insert(k);
}

/// Верна ли sha1 файла: по штампу (тогда — в список фоновой проверки) или полной проверкой.
fn sha1_ok(path: &Path, m: &std::fs::Metadata, sha1: &str) -> bool {
    {
        let mut g = STAMPS.lock().unwrap();
        if let Some(s) = g.as_mut() {
            if let Some(k) = stamp_key(&s.root, path) {
                if let Some((sz, mt, h, at)) = s.map.get(&k) {
                    if *sz == m.len()
                        && *mt == mtime_ms(m)
                        && h == sha1
                        && stamp_fresh(*at, now_secs())
                    {
                        s.later.push((path.to_path_buf(), sha1.to_string()));
                        return true;
                    }
                }
            }
        }
    }
    let ok = sha1_file(path).as_deref() == Some(sha1);
    if ok {
        stamp_ok(path, sha1);
    }
    ok
}

/// Полная проверка файлов, принятых по штампу: испорченные — из штампа вон. (проверено, испорченные)
fn recheck_later() -> (usize, Vec<PathBuf>) {
    let list = match STAMPS.lock().unwrap().as_mut() {
        Some(s) => std::mem::take(&mut s.later),
        None => return (0, Vec::new()),
    };
    let mut bad = Vec::new();
    let mut good = Vec::new();
    for (path, h) in &list {
        if sha1_file(path).as_deref() == Some(h.as_str()) {
            good.push(path);
        } else {
            bad.push(path.clone());
        }
    }
    {
        let mut g = STAMPS.lock().unwrap();
        if let Some(s) = g.as_mut() {
            let now = now_secs();
            for path in good {
                if let Some(k) = stamp_key(&s.root, path) {
                    if let Some(e) = s.map.get_mut(&k) {
                        e.3 = now;
                        s.touched.insert(k);
                    }
                }
            }
            for b in &bad {
                if let Some(k) = stamp_key(&s.root, b) {
                    s.map.remove(&k);
                    s.touched.remove(&k);
                    s.removed.insert(k);
                }
            }
        }
    }
    stamps_save();
    (list.len(), bad)
}

/// Полная проверка файлов, принятых при запуске по штампу (фоном, после запуска игры). (проверено, испорчено)
pub fn verify_later(p: &Shared) -> (usize, usize) {
    let (n, bad) = recheck_later();
    for b in &bad {
        log(
            p,
            format!(
                "Файл повреждён: {} — при следующем запуске скачается заново. Перезапусти игру.",
                b.display()
            ),
        );
    }
    (n, bad.len())
}

/// Через сколько секунд после запуска игры фоновая проверка файлов, принятых по штампу.
const VERIFY_DELAY_SECS: u64 = if cfg!(test) { 0 } else { 25 };

/// Обязательная фоновая проверка после запуска игры (`Installed::verify`): `run()` — сейчас; не позвали — уйдёт в
/// фоновый поток, когда `Installed` удалится (после `command()`).
pub struct VerifyLater {
    p: Option<Shared>,
}

impl VerifyLater {
    pub fn run(mut self) -> (usize, usize) {
        match self.p.take() {
            Some(p) => verify_later(&p),
            None => (0, 0),
        }
    }
}

impl Drop for VerifyLater {
    fn drop(&mut self) {
        if let Some(p) = self.p.take() {
            std::thread::spawn(move || {
                // не отнимать диск и ядро у старта игры (FAST-START26): чтение сотен МБ ресурсов — когда игра уже загрузилась
                std::thread::sleep(std::time::Duration::from_secs(VERIFY_DELAY_SECS));
                verify_later(&p);
            });
        }
    }
}

/// Сколько файлов скачано (починка: сколько исправлено).
pub static FETCHED: AtomicUsize = AtomicUsize::new(0);

/// «312 из 590 МБ · 8,4 МБ/с · ещё 35 с»; bps 0 — скорость ещё не ясна.
pub fn speed(got: u64, all: u64, bps: f64) -> String {
    const M: f64 = 1048576.0;
    let (g, a) = (got as f64 / M, all as f64 / M);
    let mut s = if a < 10.0 {
        format!("{g:.1} из {a:.1} МБ")
    } else {
        format!("{g:.0} из {a:.0} МБ")
    };
    if bps >= 1024.0 {
        s += &if bps >= M {
            format!(" · {:.1} МБ/с", bps / M)
        } else {
            format!(" · {:.0} КБ/с", bps / 1024.0)
        };
        let left = (all.saturating_sub(got) as f64 / bps).round() as u64;
        if left >= 2 {
            s += &match left {
                0..=59 => format!(" · ещё {left} с"),
                60..=3599 => format!(" · ещё {} мин", (left + 30) / 60),
                _ => format!(" · ещё {} ч {} мин", left / 3600, left % 3600 / 60),
            };
        }
    }
    s.replace('.', ",")
}

/// «Проверить файлы»: забыть всё, чему верили на слово (штамп, отметки .ok Java, копия загрузчика), — установка сверит
/// каждый файл и скачает испорченные. Настройки и папку игрока не трогает.
pub fn distrust(paths: &Paths) {
    let mut marks = vec![paths.sys().join(STAMP_FILE)];
    for e in std::fs::read_dir(paths.sys().join("runtime"))
        .into_iter()
        .flatten()
        .flatten()
    {
        marks.push(e.path().join(".ok"));
        marks.push(e.path().join(".manifest.json"));
    }
    for f in marks {
        let _ = std::fs::remove_file(f);
    }
    let _ = std::fs::remove_dir_all(paths.sys().join("loader26"));
    *STAMPS.lock().unwrap() = None;
}

/// «Проверить файлы» целиком: distrust + установка. Ok(сколько файлов исправлено).
pub fn repair(p: &Shared, paths: &Paths, loader: Option<&Path>) -> Res<usize> {
    status(p, "Проверяю файлы игры…");
    distrust(paths);
    FETCHED.store(0, Ordering::SeqCst);
    let inst = install(p, paths, loader)?;
    let _ = inst.verify.run(); // штампа нет — проверять фоном нечего, но и не оставлять поток
    let n = FETCHED.load(Ordering::SeqCst);
    status(
        p,
        match n {
            0 => "Файлы проверены: всё в порядке".to_string(),
            n => format!("Файлы проверены: исправлено {n}"),
        },
    );
    Ok(n)
}

pub struct Job {
    pub url: String,
    pub path: PathBuf,
    pub sha1: Option<String>,
    pub size: Option<u64>,
    /// можно доверять штампу — только данные (ресурсы и их индекс); код (jar, Java) — полная sha1 каждый запуск
    pub stamp: bool,
}

impl Job {
    fn ok(&self) -> bool {
        crate::home::know(&self.path); // остальное в system/ — лишнее
        let Ok(m) = std::fs::metadata(&self.path) else {
            return false;
        };
        if let Some(sz) = self.size {
            if m.len() != sz {
                return false;
            }
        }
        match &self.sha1 {
            // код — всегда полностью
            Some(h) if !self.stamp => sha1_file(&self.path).as_deref() == Some(h.as_str()),
            // большие данные — по штампу или полностью, мелкие — по размеру
            Some(h) if self.size.map_or(true, |s| s > SMALL) => sha1_ok(&self.path, &m, h),
            _ => true,
        }
    }
    fn fetch(&self) -> Res<()> {
        if !self.url.starts_with("https://")
            || self
                .path
                .components()
                .any(|c| matches!(c, std::path::Component::ParentDir))
        {
            return Err("Invalid download path".into());
        }
        if let Some(d) = self.path.parent() {
            std::fs::create_dir_all(d).map_err(|e| e.to_string())?;
        }
        let urls: Vec<String> = [Some(self.url.clone()), mirror(&self.url)]
            .into_iter()
            .flatten()
            .collect();
        let mut last = String::new();
        // повтор, если байты пришли битые (sha1 не совпал); сетевые ошибки net::get повторяет сам
        for _ in 0..3 {
            match crate::net::get(&urls, self.size.unwrap_or(0), 1 << 30) {
                Ok(buf) => {
                    if let Some(h) = &self.sha1 {
                        if &sha1_smol::Sha1::from(&buf).digest().to_string() != h {
                            last = format!("sha1 не совпал: {}", self.path.display());
                            continue;
                        }
                    }
                    let tmp = part(&self.path);
                    std::fs::write(&tmp, &buf)
                        .and_then(|_| std::fs::rename(&tmp, &self.path))
                        .map_err(|e| {
                            let _ = std::fs::remove_file(&tmp);
                            format!("запись {}: {e}", self.path.display())
                        })?;
                    if let (Some(h), true) = (&self.sha1, self.stamp) {
                        stamp_ok(&self.path, h);
                    }
                    return Ok(());
                }
                Err(e) => {
                    last = e;
                    break;
                }
            }
        }
        Err(net_error(&self.url, &last))
    }
}

/// Временный файл рядом с path: полное имя + номер процесса и счётчик.
fn part(path: &Path) -> PathBuf {
    static N: AtomicUsize = AtomicUsize::new(0);
    let mut s = path.as_os_str().to_owned();
    s.push(format!(
        ".{}-{}.part",
        std::process::id(),
        N.fetch_add(1, Ordering::Relaxed)
    ));
    PathBuf::from(s)
}

/// Какие файлы нужно (до)качать: проверка (полная sha1 кода, штамп данных) — во все ядра сразу, порядок прежний.
/// Сотни МБ Java, библиотек и client.jar по одному потоку — ≈1 с на каждом запуске; так — в разы быстрее (FAST-START26).
fn not_ok(jobs: Vec<Job>) -> Vec<Job> {
    let n = std::thread::available_parallelism().map_or(4, |n| n.get()).clamp(1, 8);
    if jobs.len() < 8 || n == 1 {
        return jobs.into_iter().filter(|j| !j.ok()).collect();
    }
    let next = AtomicUsize::new(0);
    let bad: Vec<bool> = {
        let flags: Vec<AtomicBool> = (0..jobs.len()).map(|_| AtomicBool::new(false)).collect();
        std::thread::scope(|sc| {
            for _ in 0..n {
                sc.spawn(|| loop {
                    let i = next.fetch_add(1, Ordering::Relaxed);
                    let Some(j) = jobs.get(i) else { break };
                    if !j.ok() {
                        flags[i].store(true, Ordering::Relaxed);
                    }
                });
            }
        });
        flags.into_iter().map(AtomicBool::into_inner).collect()
    };
    jobs.into_iter().zip(bad).filter(|(_, b)| *b).map(|(j, _)| j).collect()
}

/// Качает список файлов в 16 потоков (уже скачанные и верные пропускает). Больше 3 МБ — строка со скоростью.
fn download_all(p: &Shared, what: &str, jobs: Vec<Job>) -> Res<()> {
    // в индексе ресурсов один и тот же файл встречается под разными именами — качаем его один раз
    let mut seen = std::collections::HashSet::new();
    let jobs: Vec<Job> = jobs
        .into_iter()
        .filter(|j| seen.insert(j.path.clone()))
        .collect();
    let jobs = not_ok(jobs);
    if jobs.is_empty() {
        return Ok(());
    }
    let total = jobs.len();
    let bytes: u64 = jobs.iter().filter_map(|j| j.size).sum();
    let big = bytes > 3 << 20; // мелочь — по числу файлов
    {
        let mut g = p.lock().unwrap();
        g.log.push(format!("{what}: скачиваю {total} файлов"));
        g.status = if big {
            format!("{what}…")
        } else {
            format!("{what}: 0/{total}")
        };
        g.done = 0;
        g.total = if big { (bytes >> 10) as usize } else { total };
    }
    let end = Arc::new(AtomicBool::new(false));
    if big {
        let (p, end, what, net0) = (
            p.clone(),
            end.clone(),
            what.to_string(),
            crate::net::NET.load(Ordering::Relaxed),
        );
        std::thread::spawn(move || {
            let mut w: VecDeque<(std::time::Instant, u64)> = VecDeque::new(); // последние 6 с
            loop {
                let now = std::time::Instant::now();
                let got = crate::net::NET
                    .load(Ordering::Relaxed)
                    .saturating_sub(net0)
                    .min(bytes);
                w.push_back((now, got));
                while w.len() > 2 && (now - w[0].0).as_secs() >= 6 {
                    w.pop_front();
                }
                let dt = (now - w[0].0).as_secs_f64();
                let bps = if dt < 0.9 {
                    0.0
                } else {
                    (got - w[0].1) as f64 / dt
                };
                let text = speed(got, bytes, bps);
                {
                    let mut g = p.lock().unwrap();
                    if end.load(Ordering::SeqCst) {
                        return;
                    }
                    g.done = (got >> 10) as usize;
                    g.status = format!("{what}: {text}");
                }
                std::thread::sleep(std::time::Duration::from_millis(400));
            }
        });
    }
    let queue = Arc::new(Mutex::new(VecDeque::from(jobs)));
    let done = Arc::new(AtomicUsize::new(0));
    let err: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
    let mut hs = Vec::new();
    for _ in 0..16 {
        let (q, d, e, p, what) = (
            queue.clone(),
            done.clone(),
            err.clone(),
            p.clone(),
            what.to_string(),
        );
        hs.push(std::thread::spawn(move || loop {
            if e.lock().unwrap().is_some() {
                break;
            }
            let Some(j) = q.lock().unwrap().pop_front() else {
                break;
            };
            if let Err(x) = j.fetch() {
                e.lock().unwrap().get_or_insert(x);
                break;
            }
            let n = d.fetch_add(1, Ordering::Relaxed) + 1;
            FETCHED.fetch_add(1, Ordering::Relaxed);
            if big {
                continue;
            }
            let mut g = p.lock().unwrap();
            g.done = n;
            g.status = format!("{what}: {n}/{total}");
        }));
    }
    for h in hs {
        let _ = h.join();
    }
    {
        let _g = p.lock().unwrap(); // счётчик скорости больше не перепишет строку состояния
        end.store(true, Ordering::SeqCst);
    }
    let e = err.lock().unwrap().take();
    match e {
        Some(e) => Err(e),
        None => Ok(()),
    }
}

/// Папка данных (docs: README «Папка данных»): game/ — своё у игрока, system/ — всё, чем управляет лаунчер (home.rs).
#[derive(Clone)]
pub struct Paths {
    pub root: PathBuf,
}

impl Paths {
    /// CADANCE26_HOME — своя папка (проверки); Windows — %LOCALAPPDATA%\Cadance26, macOS — ~/Library/Application
    /// Support/Cadance26, Linux — ~/.cadance26.
    pub fn new() -> Res<Self> {
        if let Some(h) = std::env::var_os("CADANCE26_HOME").filter(|h| !h.is_empty()) {
            return Ok(Self { root: PathBuf::from(h) });
        }
        let home = || std::env::var_os("HOME").map(PathBuf::from).ok_or("HOME");
        let root = if cfg!(target_os = "macos") {
            home()?.join("Library/Application Support/Cadance26")
        } else if cfg!(windows) {
            PathBuf::from(std::env::var_os("LOCALAPPDATA").ok_or("LOCALAPPDATA")?).join("Cadance26")
        } else {
            home()?.join(".cadance26")
        };
        Ok(Self { root })
    }
    /// Переезд в system/ не вышел (открыта игра) — всё на прежних местах (home.rs).
    pub fn legacy(&self) -> bool {
        crate::home::legacy(&self.root)
    }
    pub fn game(&self) -> PathBuf {
        self.root.join("game")
    }
    pub fn sys(&self) -> PathBuf {
        if self.legacy() {
            self.root.clone()
        } else {
            self.root.join("system")
        }
    }
    pub fn libs(&self) -> PathBuf {
        self.sys().join("libraries")
    }
    pub fn assets(&self) -> PathBuf {
        self.sys().join("assets")
    }
    pub fn version_dir(&self) -> PathBuf {
        self.sys().join("versions").join(VERSION)
    }
    pub fn java_dir(&self, component: &str) -> PathBuf {
        self.sys().join("runtime").join(component)
    }
    /// Журнал вывода игры (до log4j: premain загрузчика, VerifyError) — его читают trouble.rs и отчёт.
    pub fn game_log(&self) -> PathBuf {
        self.game().join("logs").join("cadance26-game.log")
    }
}

fn str_of<'a>(v: &'a Value, k: &str) -> Res<&'a str> {
    v[k].as_str().ok_or_else(|| format!("нет поля {k}"))
}

// ---------- Java ----------

/// Компонент Java у Mojang: 25 → java-runtime-epsilon, 8 → jre-legacy.
pub fn java_component(major: u32) -> &'static str {
    if major == 8 {
        "jre-legacy"
    } else {
        "java-runtime-epsilon"
    }
}

/// Платформа в списке Java Mojang. На Linux windows-x64 не выбирать никогда.
fn java_platform() -> &'static str {
    match (
        cfg!(target_os = "macos"),
        cfg!(windows),
        cfg!(target_arch = "aarch64"),
    ) {
        (true, _, true) => "mac-os-arm64",
        (true, _, false) => "mac-os",
        (_, true, true) => "windows-arm64",
        (_, true, false) => "windows-x64",
        (_, _, true) => "linux-arm64",
        _ => "linux",
    }
}

fn java_exe() -> &'static str {
    if cfg!(target_os = "macos") {
        "jre.bundle/Contents/Home/bin/java"
    } else if cfg!(windows) {
        "bin/javaw.exe"
    } else {
        "bin/java"
    }
}

/// Java Mojang. Список файлов сохраняется рядом (.manifest.json): при каждом запуске все файлы Java сверяются по sha1
/// без сети. .ok — установка была полной (без него список берётся у Mojang заново).
fn install_java(p: &Shared, paths: &Paths, major: u32) -> Res<PathBuf> {
    let comp = java_component(major);
    let jdir = paths.java_dir(comp);
    let javaw = jdir.join(java_exe());
    let (marker, cache) = (jdir.join(".ok"), jdir.join(".manifest.json"));
    crate::home::know(&marker);
    crate::home::know(&cache);
    let what = format!("Java {major}");
    let saved: Option<Value> = marker
        .is_file()
        .then(|| std::fs::read(&cache).ok())
        .flatten()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .filter(|m: &Value| m["files"].is_object());
    let man = match saved {
        Some(m) => m,
        None => {
            let _ = std::fs::remove_file(&marker);
            status(p, format!("{what}: получаю список файлов"));
            let all = get_json(JAVA_ALL)?;
            let murl = all[java_platform()][comp][0]["manifest"]["url"]
                .as_str()
                .ok_or(format!("нет {comp} для {}", java_platform()))?
                .to_string();
            get_json(&murl)?
        }
    };
    let files = man["files"].as_object().ok_or("пустой манифест Java")?;
    let mut jobs = Vec::new();
    for (rel, f) in files {
        if Path::new(rel)
            .components()
            .any(|c| !matches!(c, std::path::Component::Normal(_)))
        {
            return Err("Invalid Java path".into());
        }
        let dest = jdir.join(rel);
        match f["type"].as_str() {
            Some("directory") => {
                std::fs::create_dir_all(&dest).map_err(|e| e.to_string())?;
            }
            Some("file") => {
                let raw = &f["downloads"]["raw"];
                jobs.push(Job {
                    url: str_of(raw, "url")?.to_string(),
                    path: dest,
                    sha1: raw["sha1"].as_str().map(String::from),
                    size: raw["size"].as_u64(),
                    stamp: false,
                });
            }
            _ => {}
        }
    }
    download_all(p, &what, jobs)?;
    #[cfg(unix)]
    for (rel, f) in files {
        use std::os::unix::fs::PermissionsExt;
        let path = jdir.join(rel);
        if f["executable"] == true {
            std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o755))
                .map_err(|e| e.to_string())?;
        }
        if f["type"] == "link" && !path.is_symlink() {
            std::os::unix::fs::symlink(str_of(f, "target")?, path).map_err(|e| e.to_string())?;
        }
    }
    if !javaw.exists() {
        return Err(format!("после скачивания нет java: {}", javaw.display()));
    }
    if !marker.is_file() {
        std::fs::write(&cache, serde_json::to_vec(&man).unwrap()).map_err(|e| e.to_string())?;
        std::fs::write(&marker, b"ok").map_err(|e| e.to_string())?;
    }
    Ok(javaw)
}

// ---------- Minecraft ----------

fn os_name() -> &'static str {
    if cfg!(target_os = "macos") {
        "osx"
    } else if cfg!(windows) {
        "windows"
    } else {
        "linux"
    }
}

fn rules_allow(lib: &Value) -> bool {
    let Some(rules) = lib["rules"].as_array() else {
        return true;
    };
    let mut allow = false;
    for r in rules {
        let os_ok = match r["os"]["name"].as_str() {
            None => true,
            Some(n) => n == os_name(),
        };
        if os_ok {
            allow = r["action"].as_str() == Some("allow");
        }
    }
    allow
}

pub fn offline_uuid(name: &str) -> String {
    let mut d = md5::compute(format!("OfflinePlayer:{name}")).0;
    d[6] = (d[6] & 0x0f) | 0x30;
    d[8] = (d[8] & 0x3f) | 0x80;
    d.iter().map(|b| format!("{b:02x}")).collect()
}

pub struct Installed {
    pub java: PathBuf,
    /// конфиг логов Mojang: (аргумент с ${path}, файл) — в нём выключены подстановки ${...} (Log4Shell)
    pub log_config: (String, PathBuf),
    pub classpath: Vec<PathBuf>,
    pub asset_index: String,
    /// путь загрузчика для -javaagent от папки игры (ASCII, без «=»)
    pub agent: String,
    /// полная проверка файлов, принятых по штампу: `inst.verify.run()` после запуска игры, иначе — сама фоном
    pub verify: VerifyLater,
    /// время шагов установки: «Java 120, библиотеки и client.jar 210, … мс»
    pub steps: String,
}

/// Вшитый в приложение загрузчик (Mac: Cadance26.app/Contents/Resources/loader26/loader26.jar, ставит capi.rs cad_init).
pub static BUNDLED_LOADER: std::sync::OnceLock<PathBuf> = std::sync::OnceLock::new();

/// Где взять загрузчик: свой путь (upd26), CADANCE26_LOADER, loader26.jar рядом с exe (раздача игрокам), вшитый в
/// приложение Mac, dist сборки.
pub fn loader_source(given: Option<&Path>) -> Res<PathBuf> {
    let near_exe = std::env::current_exe()
        .ok()
        .and_then(|e| e.parent().map(|d| d.join("loader26.jar")))
        .filter(|p| p.is_file());
    let loader = given
        .map(Path::to_path_buf)
        .or_else(|| std::env::var_os("CADANCE26_LOADER").map(PathBuf::from))
        .or(near_exe)
        .or_else(|| BUNDLED_LOADER.get().filter(|p| p.is_file()).cloned())
        .unwrap_or_else(|| {
            PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../loader26/dist/loader26.jar")
        });
    let loader = std::path::absolute(loader).map_err(|e| e.to_string())?;
    let dir = loader.parent().unwrap_or(Path::new("."));
    if !loader.is_file() || LOADER_LIBS.iter().any(|a| !dir.join("lib").join(a).is_file()) {
        return Err(
            "нет загрузчика loader26 — соберите loader26 или задайте CADANCE26_LOADER (рядом нужна папка lib)".into(),
        );
    }
    Ok(loader)
}

/// Путь загрузчика для -javaagent от папки игры: в полном пути бывают русские буквы и «=» — с ними Java агент не
/// находит и не запускает игру. Только относительный ASCII-путь без «=» и только jar с Premain-Class (как hot_agent 1.8.9).
fn agent_path(game: &Path, jar: &Path) -> Option<String> {
    let mut up = 0;
    let mut base = game;
    let rel = loop {
        if let Ok(r) = jar.strip_prefix(base) {
            break r;
        }
        base = base.parent()?;
        up += 1;
    };
    let rel = "../".repeat(up) + &rel.to_str()?.replace('\\', "/");
    if up > 3 || !rel.is_ascii() || rel.contains('=') || rel.contains(' ') {
        return None;
    }
    let mut m = String::new();
    let mut z = zip::ZipArchive::new(std::fs::File::open(jar).ok()?).ok()?;
    z.by_name("META-INF/MANIFEST.MF").ok()?.read_to_string(&mut m).ok()?;
    m.lines().any(|l| l.trim() == PREMAIN).then_some(rel)
}

fn copy_if_changed(from: &Path, to: &Path) -> Res<()> {
    crate::home::know(to);
    let src = std::fs::read(from).map_err(|e| format!("{}: {e}", from.display()))?;
    if std::fs::read(to).ok().as_deref() == Some(&src[..]) {
        return Ok(());
    }
    std::fs::create_dir_all(to.parent().unwrap()).map_err(|e| e.to_string())?;
    let tmp = part(to);
    std::fs::write(&tmp, &src)
        .and_then(|_| std::fs::rename(&tmp, to))
        .map_err(|e| {
            let _ = std::fs::remove_file(&tmp);
            format!("{}: {e}", to.display())
        })
}

/// Агент для игры: загрузчик на своём месте, если путь годится, иначе копия в system/loader26 (путь от game/ — ASCII).
fn agent_for(paths: &Paths, src: &Path) -> Res<String> {
    if let Some(a) = agent_path(&paths.game(), src) {
        return Ok(a);
    }
    let dir = paths.sys().join("loader26");
    let jar = dir.join("loader26.jar");
    copy_if_changed(src, &jar)?;
    for l in LOADER_LIBS {
        copy_if_changed(&src.parent().unwrap().join("lib").join(l), &dir.join("lib").join(l))?;
    }
    agent_path(&paths.game(), &jar)
        .ok_or_else(|| "загрузчик loader26 повреждён (нет Premain-Class) — нажми «Проверить файлы»".to_string())
}

/// Установить или проверить всё для запуска. Упало — возможно, из-за файла, принятого по штампу: проверить такие
/// полностью сейчас и, если нашлись испорченные, повторить (они скачаются заново).
pub fn install(p: &Shared, paths: &Paths, loader: Option<&Path>) -> Res<Installed> {
    install_with(p, paths, &|| loader.map(Path::to_path_buf))
}

/// То же, но загрузчик спрашивается только в конце (после проверки файлов): лаунчер узнаёт про выпуск загрузчика
/// (upd26, сеть) параллельно с проверкой. loader может быть вызван дважды — повтор установки.
pub fn install_with(p: &Shared, paths: &Paths, loader: &(dyn Fn() -> Option<PathBuf> + Sync)) -> Res<Installed> {
    stamps_load(&paths.sys());
    crate::home::forget();
    let fast = crate::settings::Settings::load(paths).fast();
    let mut r = install_inner(p, paths, loader, fast);
    if r.is_err() {
        let (_, bad) = recheck_later();
        if !bad.is_empty() {
            log(
                p,
                format!(
                    "Файлы, принятые по штампу, испорчены ({}) — проверяю и скачиваю заново",
                    bad.len()
                ),
            );
            r = install_inner(p, paths, loader, fast);
        }
    }
    stamps_save();
    r
}

fn install_inner(p: &Shared, paths: &Paths, loader: &(dyn Fn() -> Option<PathBuf> + Sync), fast: bool) -> Res<Installed> {
    // время шагов — в журнал загрузчика (HOKA26_LAUNCH) и --prepare-only
    let mut t = std::time::Instant::now();
    let mut steps: Vec<String> = Vec::new();
    let mut step = |what: &str| {
        steps.push(format!("{what} {}", t.elapsed().as_millis()));
        t = std::time::Instant::now();
    };
    let java = install_java(p, paths, JAVA_MAJOR)?;
    step("Java");
    status(p, format!("Minecraft {VERSION}: описание версии"));
    let dir = paths.version_dir();
    let vj = dir.join(format!("{VERSION}.json"));
    crate::home::know(&vj);
    let v: Value = match std::fs::read(&vj)
        .ok()
        .and_then(|b| serde_json::from_slice::<Value>(&b).ok())
        .filter(|v| v["id"] == VERSION)
    {
        Some(v) => v,
        None => {
            let man = get_json(MANIFEST)?;
            let url = man["versions"]
                .as_array()
                .and_then(|a| a.iter().find(|x| x["id"] == VERSION))
                .and_then(|x| x["url"].as_str())
                .ok_or(format!("в манифесте Mojang нет {VERSION}"))?
                .to_string();
            let v = get_json(&url)?;
            std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
            std::fs::write(&vj, serde_json::to_vec(&v).unwrap()).map_err(|e| e.to_string())?;
            v
        }
    };
    if v["id"] != VERSION || v["javaVersion"]["majorVersion"] != JAVA_MAJOR {
        return Err("Invalid version".into());
    }
    let jar = dir.join(format!("{VERSION}.jar"));
    let cl = &v["downloads"]["client"];
    let mut jobs = vec![Job {
        url: str_of(cl, "url")?.to_string(),
        path: jar.clone(),
        sha1: cl["sha1"].as_str().map(String::from),
        size: cl["size"].as_u64(),
        stamp: false,
    }];
    let mut cp = Vec::new();
    for lib in v["libraries"].as_array().ok_or("нет libraries")? {
        if !rules_allow(lib) {
            continue;
        }
        let Some(a) = lib["downloads"].get("artifact").filter(|a| a.is_object()) else {
            continue;
        };
        let rel = str_of(a, "path")?;
        if rel.contains("natives-")
            && (rel.ends_with("-arm64.jar") != cfg!(target_arch = "aarch64")
                || rel.ends_with("-x86.jar"))
        {
            continue;
        }
        if Path::new(rel)
            .components()
            .any(|c| !matches!(c, std::path::Component::Normal(_)))
        {
            return Err("Invalid library path".into());
        }
        let f = paths.libs().join(rel);
        jobs.push(Job {
            url: str_of(a, "url")?.to_string(),
            path: f.clone(),
            sha1: a["sha1"].as_str().map(String::from),
            size: a["size"].as_u64(),
            stamp: false,
        });
        cp.push(f);
    }
    let client = jar;
    // Log4Shell: конфиг логов от Mojang, в нём подстановки ${...} в сообщениях выключены
    let lc = &v["logging"]["client"];
    let (Some(arg), Some(f)) = (lc["argument"].as_str(), lc.get("file").filter(|f| f.is_object())) else {
        return Err("в описании версии нет конфига логов — без него игра уязвима к Log4Shell".into());
    };
    let id = str_of(f, "id")?;
    if id.contains(['/', '\\']) || id.starts_with('.') {
        return Err("Invalid log config".into());
    }
    let lpath = paths.assets().join("log_configs").join(id);
    jobs.push(Job {
        url: str_of(f, "url")?.to_string(),
        path: lpath.clone(),
        sha1: f["sha1"].as_str().map(String::from),
        size: f["size"].as_u64(),
        stamp: false,
    });
    let log_config = (arg.to_string(), lpath);
    download_all(p, "Библиотеки", jobs)?;
    step("библиотеки и client.jar");
    // client.jar без подписи Mojang (уже проверен по sha1): Java не сверяет SHA-384 каждого класса и не разбирает
    // манифест 5 МБ при старте (FAST-START26). Не вышло — обычный jar.
    let fast_jar = if fast {
        match fast_jar(&client) {
            Ok(f) => Some(f),
            Err(e) => {
                log(p, format!("Быстрый запуск: client.jar без подписи не собран ({e}) — беру обычный"));
                None
            }
        }
    } else {
        None
    };
    cp.push(fast_jar.unwrap_or(client));
    if fast {
        step("client.jar без подписи");
    }

    status(p, "Ресурсы: индекс");
    let ai = &v["assetIndex"];
    let id = str_of(ai, "id")?.to_string();
    if !id.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'.' || c == b'_' || c == b'-') {
        return Err("Invalid asset index".into());
    }
    let idx = paths.assets().join("indexes").join(format!("{id}.json"));
    let ij = Job {
        url: str_of(ai, "url")?.to_string(),
        path: idx.clone(),
        sha1: ai["sha1"].as_str().map(String::from),
        size: None,
        stamp: true,
    };
    if !ij.ok() {
        ij.fetch()?;
    }
    let index: Value = serde_json::from_slice(&std::fs::read(&idx).map_err(|e| e.to_string())?)
        .map_err(|e| format!("индекс ресурсов: json {e}"))?;
    let mut jobs = Vec::new();
    for (_, o) in index["objects"]
        .as_object()
        .ok_or("пустой индекс ресурсов")?
    {
        let h = str_of(o, "hash")?;
        if h.len() != 40 || !h.bytes().all(|c| c.is_ascii_hexdigit()) {
            return Err("Invalid asset hash".into());
        }
        jobs.push(Job {
            url: format!("https://resources.download.minecraft.net/{}/{h}", &h[..2]),
            path: paths.assets().join("objects").join(&h[..2]).join(h),
            sha1: Some(h.to_string()),
            size: o["size"].as_u64(),
            stamp: true,
        });
    }
    download_all(p, "Ресурсы", jobs)?;
    step("ресурсы");

    let src = loader_source(loader().as_deref())?;
    let agent = agent_for(paths, &src)?;
    step("загрузчик");
    status(p, "Проверка файлов");
    let gone = crate::home::clean(paths, true, java_component(JAVA_MAJOR));
    if !gone.is_empty() {
        log(
            p,
            format!(
                "Удалено лишних файлов: {} — {}{}",
                gone.len(),
                gone.iter().take(12).cloned().collect::<Vec<_>>().join(", "),
                if gone.len() > 12 { "…" } else { "" }
            ),
        );
    }
    std::fs::create_dir_all(paths.game()).map_err(|e| e.to_string())?;
    step("уборка");
    status(p, "Готово");
    Ok(Installed {
        java,
        log_config,
        classpath: cp,
        asset_index: id,
        agent,
        verify: VerifyLater { p: Some(p.clone()) },
        steps: steps.join(", ") + " мс",
    })
}

/// client.jar без подписи рядом с ним (`26.4.1-fast.jar`): те же байты всех файлов (сжатые — как есть, без пересжатия), без
/// META-INF/*.SF|RSA|DSA|EC и с манифестом из одной главной части. Собирается заново в памяти при каждом запуске из
/// проверенного client.jar и сверяется с диском (≈0,1 с): подменённый файл не пройдёт, он перепишется.
pub fn fast_jar(client: &Path) -> Res<PathBuf> {
    let dst = client.with_file_name(format!("{VERSION}-fast.jar"));
    crate::home::know(&dst);
    let src = std::fs::read(client).map_err(|e| format!("{}: {e}", client.display()))?;
    let bytes = unsigned_jar(&src)?;
    if std::fs::read(&dst).ok().as_deref() != Some(&bytes[..]) {
        let tmp = part(&dst);
        std::fs::write(&tmp, &bytes).and_then(|_| std::fs::rename(&tmp, &dst)).map_err(|e| {
            let _ = std::fs::remove_file(&tmp);
            format!("{}: {e}", dst.display())
        })?;
    }
    Ok(dst)
}

/// Подпись jar: META-INF/<имя>.SF|RSA|DSA|EC (только верхний уровень META-INF, как у JarFile).
fn signature_file(name: &str) -> bool {
    let up = name.to_ascii_uppercase();
    up.strip_prefix("META-INF/")
        .is_some_and(|r| !r.contains('/') && [".SF", ".RSA", ".DSA", ".EC"].iter().any(|e| r.ends_with(e)))
}

fn unsigned_jar(src: &[u8]) -> Res<Vec<u8>> {
    use std::io::Write;
    let e = |e: zip::result::ZipError| format!("client.jar: {e}");
    let mut z = zip::ZipArchive::new(std::io::Cursor::new(src)).map_err(e)?;
    let mut w = zip::ZipWriter::new(std::io::Cursor::new(Vec::with_capacity(src.len())));
    for i in 0..z.len() {
        let name = z.by_index_raw(i).map_err(e)?.name().to_string();
        if signature_file(&name) {
            continue;
        }
        if name.eq_ignore_ascii_case("META-INF/MANIFEST.MF") {
            let mut m = String::new();
            z.by_index(i).map_err(e)?.read_to_string(&mut m).map_err(|x| format!("client.jar: манифест: {x}"))?;
            let m = m.replace("\r\n", "\n");
            let main = m.split("\n\n").next().unwrap_or("").trim_end();
            let opts = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Stored)
                .last_modified_time(zip::DateTime::default());
            w.start_file(name, opts).map_err(e)?;
            w.write_all(format!("{}\r\n\r\n", main.replace('\n', "\r\n")).as_bytes()).map_err(|x| x.to_string())?;
            continue;
        }
        let f = z.by_index_raw(i).map_err(e)?;
        w.raw_copy_file(f).map_err(e)?;
    }
    Ok(w.finish().map_err(e)?.into_inner())
}

#[cfg(windows)]
pub fn no_window(c: &mut Command) {
    use std::os::windows::process::CommandExt;
    c.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
}
#[cfg(not(windows))]
pub fn no_window(_: &mut Command) {}

/// Что нужно для команды запуска (settings.rs Settings::launch_opts).
#[derive(Clone, Debug, Default)]
pub struct LaunchOpts {
    pub nick: String,
    /// «хост:порт» ИМЕНЕМ, не IP (--quickPlayMultiplayer)
    pub server: String,
    /// -Xmx, 1024..8192
    pub mem_mb: u32,
    /// -Xms, МБ; 0 — равно -Xmx (вся куча сразу)
    pub xms_mb: u32,
    /// "zgc" | "g1"
    pub gc: String,
    /// запись Java Flight Recorder в game/bench
    pub jfr: bool,
    /// автонастройка качества (-Dhonoka.auto)
    pub auto: bool,
    /// свои ключи Java (-Dhonoka.go, -Dhonoka.pilot)
    pub extra: Vec<String>,
    /// AOT-кэш классов (aot.rs; настройка «Кэш классов Java», только G1 и client.jar без подписи), если готов
    pub aot: bool,
    /// HOKA26_HOSTS: кому загрузчик может отвечать ключом (Auth.trusted)
    pub hosts: Vec<String>,
}

/// Чужие переменные, через которые в Java подсовывают свой код (-javaagent, classpath).
pub const FOREIGN_ENV: [&str; 4] = ["JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS", "CLASSPATH"];

pub fn command(paths: &Paths, inst: &Installed, o: &LaunchOpts) -> Command {
    let game = paths.game();
    let _ = first_options(&game, old_options().as_deref());
    let mut c = Command::new(&inst.java);
    c.current_dir(&game);
    for k in FOREIGN_ENV {
        c.env_remove(k);
    }
    c.env("HOKA26_HOSTS", o.hosts.join(","));
    if cfg!(target_os = "macos") {
        c.arg("-XstartOnFirstThread");
    }
    // на сильных — вся память сразу: Java не тратит время на расширение кучи (без AlwaysPreTouch — FAST-START З1);
    // на слабых — меньше: куча растёт по нужде и не отнимает память у системы и встроенной видеокарты
    let mem = o.mem_mb.clamp(1024, 8192);
    let xms = if o.xms_mb == 0 { mem } else { o.xms_mb.clamp(256, mem) };
    c.arg(format!("-Xmx{mem}M")).arg(format!("-Xms{xms}M"));
    if o.gc == "g1" {
        // G1: обычно выше средний FPS, но паузы длиннее
        c.args(["-XX:+UseG1GC", "-XX:MaxGCPauseMillis=10"]);
    } else {
        // Generational ZGC: паузы < 1 мс — меньше фризов
        c.arg("-XX:+UseZGC");
    }
    // AOT-кэш классов (Java 25, по умолчанию выкл): только G1 и только готовый для этих Java, jar и загрузчика;
    // не подошёл — Java (режим auto) без него, игра не ждёт
    if o.aot && o.gc == "g1" && crate::aot::env_on() {
        if let Some(a) = crate::aot::key_for(paths, &inst.java, &inst.classpath, &inst.agent).and_then(|k| crate::aot::use_arg(paths, &k)) {
            c.arg(a);
        }
    }
    // компактные заголовки объектов (Java 25): меньше памяти и мусора
    c.arg("-XX:+UseCompactObjectHeaders");
    c.arg("-XX:StackShadowPages=32");
    if o.jfr {
        let dir = game.join("bench");
        let _ = std::fs::create_dir_all(&dir);
        c.arg(format!(
            "-XX:StartFlightRecording=settings=profile,maxsize=300m,dumponexit=true,filename={}",
            dir.join(format!("rec-{}.jfr", now_secs())).display()
        ));
    }
    c.args([
        "--enable-native-access=ALL-UNNAMED",
        "--sun-misc-unsafe-memory-access=allow",
        "--add-exports",
        "java.base/jdk.internal.misc=ALL-UNNAMED",
    ]);
    let (arg, path) = &inst.log_config;
    c.arg(arg.replace("${path}", &path.display().to_string()));
    c.args([
        "-Dlog4j2.formatMsgNoLookups=true",
        "-Dfile.encoding=UTF-8",
        "-Dstdout.encoding=UTF-8",
        "-Dstderr.encoding=UTF-8",
    ]);
    c.arg(format!("-Dhonoka.auto={}", o.auto as u8));
    c.args(&o.extra);
    c.arg(format!("-javaagent:{}", inst.agent));
    c.arg("-cp")
        .arg(std::env::join_paths(&inst.classpath).unwrap_or_default());
    c.args([
        "net.minecraft.client.main.Main",
        "--username",
        &o.nick,
        "--version",
        VERSION,
        "--gameDir",
    ])
    .arg(&game)
    .arg("--assetsDir")
    .arg(paths.assets())
    .args([
        "--assetIndex",
        &inst.asset_index,
        "--uuid",
        &offline_uuid(&o.nick),
        "--accessToken",
        "0",
        "--clientId",
        "0",
        "--xuid",
        "0",
        "--versionType",
        "release",
        "--quickPlayMultiplayer",
        &o.server,
    ]);
    // окно загрузки лаунчера перетекает в окно игры во весь экран без рамки (ui/boot.rs); F11 в игре — обычное окно
    if o.extra.iter().any(|e| e == FULLSCREEN) {
        c.arg("--fullscreen");
    }
    c
}

/// Ключ в LaunchOpts.extra: игра открывается во весь экран без рамки (settings.game_fullscreen).
pub const FULLSCREEN: &str = "-Dhonoka.fullscreen=1";

/// options.txt игры 1.8.9 (Cadance): язык, чувствительность мыши и угол обзора берутся оттуда.
pub fn old_options() -> Option<PathBuf> {
    let f = PathBuf::from(std::env::var_os("LOCALAPPDATA")?)
        .join("MC189")
        .join("game")
        .join("options.txt");
    f.is_file().then_some(f)
}

/// DataVersion 26.4.1 (world_version в version.json клиента): строка `version:` в options.txt. Без неё игра считает файл
/// версии 0 и строит весь DataFixerUpper (~0,35 с и ~36 МБ) — с ней fastLazyDfu помогает и на первом запуске.
/// Сверяет с игрой проверка fastInitCache (loader26/FastInitCache.java).
pub const OPTIONS_DATA_VERSION: u32 = 5141;
/// Строки первого options.txt — уже в том виде, который раньше давал DataFixerUpper от версии 0 (игра видит то же):
/// он добавлял graphicsPreset:custom, cutoutLeaves, improvedTransparency, vignette, weatherRadius, useVbo и
/// сбрасывал preferredGraphicsBackend в default (OptionsForceDefaultGraphicsApiFix) — прежний "opengl" не действовал.
/// Равенство проверяет loader26 (FastInitCache.checkOptions читает этот массив). Каждая строка — простой литерал.
const FIRST_OPTIONS: [&str; 15] = [
    "onboardAccessibility:false",
    "joinedFirstServer:true",
    "skipMultiplayerWarning:true",
    "tutorialStep:none",
    "realmsNotifications:false",
    "narrator:0",
    "renderDistance:8",
    "simulationDistance:6",
    "preferredGraphicsBackend:default",
    "graphicsPreset:custom",
    "cutoutLeaves:true",
    "improvedTransparency:false",
    "vignette:true",
    "weatherRadius:10",
    "useVbo:true",
];

/// Первый запуск: без приветственных экранов, по-русски, язык, чувствительность и FOV — как в 1.8.9 (dual.rs options()).
/// Есть options.txt — не трогать. true — записан.
pub fn first_options(game: &Path, old: Option<&Path>) -> Res<bool> {
    let f = game.join("options.txt");
    if f.exists() {
        return Ok(false);
    }
    let (mut lang, mut sens, mut fov) = ("ru_ru".to_string(), None, None);
    if let Some(t) = old.and_then(|o| std::fs::read_to_string(o).ok()) {
        let num = |v: &str| v.trim().parse::<f64>().ok().filter(|x| x.is_finite()).map(|_| v.trim().to_string());
        for l in t.lines() {
            if let Some(v) = l.strip_prefix("lang:") {
                let v = v.trim().to_lowercase();
                if (2..=12).contains(&v.len()) && v.bytes().all(|b| b.is_ascii_lowercase() || b == b'_') {
                    lang = v;
                }
            } else if let Some(v) = l.strip_prefix("mouseSensitivity:") {
                sens = num(v);
            } else if let Some(v) = l.strip_prefix("fov:") {
                fov = num(v);
            }
        }
    }
    let mut s = format!("lang:{lang}\nversion:{OPTIONS_DATA_VERSION}\n");
    for l in FIRST_OPTIONS {
        s += l;
        s.push('\n');
    }
    if let Some(v) = sens {
        s += &format!("mouseSensitivity:{v}\n");
    }
    if let Some(v) = fov {
        s += &format!("fov:{v}\n");
    }
    std::fs::create_dir_all(game).map_err(|e| e.to_string())?;
    std::fs::write(&f, s).map_err(|e| e.to_string())?;
    Ok(true)
}

/// Прежний вход окна (main.rs): установка + команда по settings.json; jvm — ключи из Settings::launch_flags main.rs.
pub fn prepare(p: &Shared, paths: &Paths, nick: &str, server: &str, jvm: &[String]) -> Res<Command> {
    let s = crate::settings::Settings::load(paths);
    let inst = install(p, paths, None)?;
    let mut o = s.launch_opts(&paths.root, nick);
    o.server = server.to_string();
    o.auto = !jvm.iter().any(|f| f == "-Dhonoka.auto=0");
    o.extra = jvm.iter().filter(|f| !f.starts_with("-Dhonoka.auto=")).cloned().collect();
    o.hosts = crate::settings::hosts(&paths.root, server);
    Ok(command(paths, &inst, &o))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(n: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("cadance26-{n}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        d
    }

    fn jar(f: &Path, manifest: &str) {
        use std::io::Write;
        std::fs::create_dir_all(f.parent().unwrap()).unwrap();
        let mut z = zip::ZipWriter::new(std::fs::File::create(f).unwrap());
        z.start_file("META-INF/MANIFEST.MF", zip::write::SimpleFileOptions::default())
            .unwrap();
        z.write_all(manifest.as_bytes()).unwrap();
        z.finish().unwrap();
    }

    #[test]
    fn agent_path_rules() {
        let d = tmp("агент=1");
        let (game, j) = (d.join("game"), d.join("system").join("loader26").join("l.jar"));
        std::fs::create_dir_all(&game).unwrap();
        jar(&j, "Manifest-Version: 1.0\r\n");
        assert_eq!(agent_path(&game, &j), None, "без Premain-Class");
        jar(&j, &format!("Manifest-Version: 1.0\r\n{PREMAIN}\r\n"));
        assert_eq!(agent_path(&game, &j).as_deref(), Some("../system/loader26/l.jar"));
        // кириллица и «=» в самом пути от игры — нет
        let bad = d.join("загрузчик").join("l.jar");
        jar(&bad, &format!("{PREMAIN}\r\n"));
        assert_eq!(agent_path(&game, &bad), None);
        assert_eq!(agent_path(&game, &d.join("нет.jar")), None);
        std::fs::remove_dir_all(&d).unwrap();
    }

    /// Загрузчик в папке с кириллицей копируется в system/loader26 вместе с lib/, путь агента — ASCII.
    #[test]
    fn agent_copied_to_ascii() {
        let d = tmp("copy");
        let src = d.join("Пользователь").join("loader26.jar");
        jar(&src, &format!("Manifest-Version: 1.0\r\n{PREMAIN}\r\n"));
        for l in LOADER_LIBS {
            std::fs::write(src.parent().unwrap().join("lib").join(l), l).ok();
            std::fs::create_dir_all(src.parent().unwrap().join("lib")).unwrap();
            std::fs::write(src.parent().unwrap().join("lib").join(l), l).unwrap();
        }
        let paths = Paths { root: d.join("root") };
        let a = agent_for(&paths, &src).unwrap();
        assert!(a.is_ascii() && !a.contains('='), "{a}");
        assert!(paths.sys().join("loader26/lib/asm-9.8.jar").is_file());
        assert_eq!(paths.game().join(&a).canonicalize().unwrap(), paths.sys().join("loader26/loader26.jar").canonicalize().unwrap());
        // битый jar не годится
        jar(&src, "Manifest-Version: 1.0\r\n");
        assert!(agent_for(&paths, &src).is_err());
        std::fs::remove_dir_all(&d).unwrap();
    }

    fn fake_installed(d: &Path) -> Installed {
        Installed {
            java: d.join("java"),
            log_config: ("-Dlog4j.configurationFile=${path}".into(), d.join("client-1.21.2.xml")),
            classpath: vec![d.join("a.jar"), d.join("b.jar")],
            asset_index: "30".into(),
            agent: "../system/loader26/loader26.jar".into(),
            verify: VerifyLater { p: None },
            steps: String::new(),
        }
    }

    /// client.jar без подписи: подписи нет, манифест — одна главная часть, остальные файлы байт в байт; повтор — тот же файл.
    #[test]
    fn fast_jar_unsigned() {
        use std::io::Write;
        let d = tmp("fastjar");
        std::fs::create_dir_all(&d).unwrap();
        let client = d.join(format!("{VERSION}.jar"));
        {
            let mut w = zip::ZipWriter::new(std::fs::File::create(&client).unwrap());
            let o = zip::write::SimpleFileOptions::default();
            w.start_file("META-INF/MANIFEST.MF", o).unwrap();
            w.write_all(b"Manifest-Version: 1.0\r\nMain-Class: net.minecraft.client.Main\r\n\r\nName: a/B.class\r\nSHA-384-Digest: xx\r\n\r\n").unwrap();
            w.start_file("META-INF/MOJANGCS.SF", o).unwrap();
            w.write_all(b"sig").unwrap();
            w.start_file("META-INF/MOJANGCS.RSA", o).unwrap();
            w.write_all(b"rsa").unwrap();
            w.start_file("META-INF/LICENSE", o).unwrap();
            w.write_all(b"lic").unwrap();
            w.start_file("a/B.class", o).unwrap();
            w.write_all(&[0xCA, 0xFE, 0xBA, 0xBE, 1, 2, 3]).unwrap();
            w.finish().unwrap();
        }
        let f = fast_jar(&client).unwrap();
        assert_eq!(f, d.join(format!("{VERSION}-fast.jar")));
        let first = std::fs::read(&f).unwrap();
        let mut z = zip::ZipArchive::new(std::fs::File::open(&f).unwrap()).unwrap();
        let names: Vec<String> = z.file_names().map(String::from).collect();
        assert_eq!(names.len(), 3, "{names:?}");
        assert!(!names.iter().any(|n| signature_file(n)) && names.contains(&"META-INF/LICENSE".into()));
        let mut m = String::new();
        z.by_name("META-INF/MANIFEST.MF").unwrap().read_to_string(&mut m).unwrap();
        assert_eq!(m, "Manifest-Version: 1.0\r\nMain-Class: net.minecraft.client.Main\r\n\r\n");
        let mut b = Vec::new();
        z.by_name("a/B.class").unwrap().read_to_end(&mut b).unwrap();
        assert_eq!(b, [0xCA, 0xFE, 0xBA, 0xBE, 1, 2, 3]);
        // подменили файл — следующий запуск соберёт заново тот же
        std::fs::write(&f, b"evil").unwrap();
        fast_jar(&client).unwrap();
        assert_eq!(std::fs::read(&f).unwrap(), first);
        assert!(signature_file("meta-inf/x.rsa") && !signature_file("META-INF/sub/X.SF") && !signature_file("a/X.SF"));
        let _ = std::fs::remove_dir_all(&d);
    }

    #[test]
    fn command_line() {
        let d = tmp("cmd");
        let paths = Paths { root: d.clone() };
        std::env::set_var("JAVA_TOOL_OPTIONS", "-javaagent:evil.jar");
        let o = LaunchOpts {
            nick: "Test_1".into(),
            server: "play.mc-ru.org:25565".into(),
            mem_mb: 3072,
            xms_mb: 0,
            gc: "g1".into(),
            jfr: false,
            auto: false,
            extra: vec!["-Dhonoka.go=cham".into()],
            aot: false,
            hosts: vec!["play.mc-ru.org:25565".into(), "cham.mc-ru.org".into()],
        };
        let c = command(&paths, &fake_installed(&d), &o);
        let a: Vec<String> = c.get_args().map(|a| a.to_string_lossy().into_owned()).collect();
        let has = |s: &str| a.iter().any(|x| x == s);
        for s in ["-Xmx3072M", "-Xms3072M", "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=10", "-XX:+UseCompactObjectHeaders",
            "--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow", "-Dfile.encoding=UTF-8",
            "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-Dhonoka.auto=0", "-Dhonoka.go=cham",
            "-javaagent:../system/loader26/loader26.jar", "play.mc-ru.org:25565"] {
            assert!(has(s), "нет {s}: {a:?}");
        }
        assert!(a.iter().any(|x| x.starts_with("-Dlog4j.configurationFile=") && x.ends_with("client-1.21.2.xml")));
        assert!(!has("-XX:+UseZGC") && !a.iter().any(|x| x.contains("${")));
        let env: Vec<(String, Option<String>)> = c
            .get_envs()
            .map(|(k, v)| (k.to_string_lossy().into(), v.map(|v| v.to_string_lossy().into())))
            .collect();
        for k in FOREIGN_ENV {
            assert!(env.contains(&(k.to_string(), None)), "{k} не убран");
        }
        assert!(env.contains(&("HOKA26_HOSTS".into(), Some("play.mc-ru.org:25565,cham.mc-ru.org".into()))));
        assert_eq!(c.get_current_dir(), Some(paths.game().as_path()));
        // ZGC и пределы памяти
        let c = command(&paths, &fake_installed(&d), &LaunchOpts { gc: "zgc".into(), mem_mb: 99999, auto: true, ..o.clone() });
        let a: Vec<String> = c.get_args().map(|a| a.to_string_lossy().into_owned()).collect();
        assert!(a.contains(&"-XX:+UseZGC".into()) && a.contains(&"-Xmx8192M".into()) && a.contains(&"-Xms8192M".into()) && a.contains(&"-Dhonoka.auto=1".into()));
        // -Xms меньше -Xmx (слабый компьютер); больше -Xmx не бывает
        for (mem, xms, want) in [(2560, 1024, "-Xms1024M"), (1024, 4096, "-Xms1024M"), (4096, 1, "-Xms256M")] {
            let c = command(&paths, &fake_installed(&d), &LaunchOpts { mem_mb: mem, xms_mb: xms, ..o.clone() });
            let a: Vec<String> = c.get_args().map(|a| a.to_string_lossy().into_owned()).collect();
            assert!(a.contains(&want.to_string()) && a.contains(&format!("-Xmx{mem}M")), "{mem}/{xms}: {a:?}");
            assert_eq!(a.iter().filter(|x| x.starts_with("-Xms")).count(), 1);
        }
        assert!(paths.game().join("options.txt").is_file());
        // AOT-кэш: готовый для этих файлов — с G1 берётся (путь от папки игры), с ZGC и без o.aot — нет
        let inst = fake_installed(&d);
        for f in [inst.java.clone(), d.join("a.jar"), d.join("b.jar"), d.join("system/loader26/loader26.jar")] {
            std::fs::create_dir_all(f.parent().unwrap()).unwrap();
            std::fs::write(&f, "x").unwrap();
        }
        let k = crate::aot::key_for(&paths, &inst.java, &inst.classpath, &inst.agent).unwrap();
        std::fs::create_dir_all(crate::aot::dir(&paths)).unwrap();
        std::fs::write(crate::aot::dir(&paths).join(format!("{k}.aot")), vec![0u8; 1 << 20]).unwrap();
        let want = format!("-XX:AOTCache=../system/aot/{k}.aot");
        for (aot, gc, yes) in [(true, "g1", true), (true, "zgc", false), (false, "g1", false)] {
            let c = command(&paths, &inst, &LaunchOpts { aot, gc: gc.into(), ..o.clone() });
            let a: Vec<String> = c.get_args().map(|a| a.to_string_lossy().into_owned()).collect();
            assert_eq!(a.contains(&want), yes, "{aot} {gc}: {a:?}");
        }
        std::env::remove_var("JAVA_TOOL_OPTIONS");
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn options_first_run() {
        let d = tmp("opts");
        let old = d.join("old.txt");
        std::fs::create_dir_all(&d).unwrap();
        std::fs::write(&old, "lang:EN_us\nmouseSensitivity:0.71830986\nfov:0.25\nfov2:x\n").unwrap();
        let g = d.join("game");
        assert!(first_options(&g, Some(&old)).unwrap());
        let t = std::fs::read_to_string(g.join("options.txt")).unwrap();
        for l in ["lang:en_us", "onboardAccessibility:false", "joinedFirstServer:true", "skipMultiplayerWarning:true",
            "tutorialStep:none", "realmsNotifications:false", "narrator:0", "renderDistance:8", "simulationDistance:6",
            "mouseSensitivity:0.71830986", "fov:0.25", "version:5141"] {
            assert!(t.lines().any(|x| x == l), "нет {l}: {t}");
        }
        // второй раз не трогает
        std::fs::write(g.join("options.txt"), "lang:de_de\n").unwrap();
        assert!(!first_options(&g, Some(&old)).unwrap());
        assert_eq!(std::fs::read_to_string(g.join("options.txt")).unwrap(), "lang:de_de\n");
        // без 1.8.9 — по-русски, без чувствительности
        let g2 = d.join("g2");
        first_options(&g2, None).unwrap();
        let t = std::fs::read_to_string(g2.join("options.txt")).unwrap();
        assert!(t.starts_with("lang:ru_ru\n") && !t.contains("mouseSensitivity"));
        // DataVersion 26.4.1: игра не гоняет файл через DataFixerUpper (fastLazyDfu)
        assert_eq!(t.lines().filter(|l| l.starts_with("version:")).collect::<Vec<_>>(), vec!["version:5141"]);
        assert!(t.lines().any(|l| l == "graphicsPreset:custom") && t.lines().any(|l| l == "preferredGraphicsBackend:default"));
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn options_data_version() {
        // 26.4.1 → world_version 5141; при смене VERSION номер надо сменить вместе (FastInitCache сверит с игрой)
        assert_eq!((VERSION, OPTIONS_DATA_VERSION), ("26.4.1", 5141));
        // строки — «ключ:значение» без переводов строки; ключи не повторяются и не задевают то, что пишется отдельно
        let mut keys = std::collections::HashSet::new();
        for l in FIRST_OPTIONS {
            let (k, v) = l.split_once(':').expect(l);
            assert!(!k.is_empty() && !v.is_empty() && !l.contains('\n') && !l.contains('\r'), "{l}");
            assert!(keys.insert(k) && !["lang", "version", "mouseSensitivity", "fov"].contains(&k), "{l}");
        }
    }

    #[test]
    fn speed_words() {
        assert_eq!(speed(312 << 20, 590 << 20, 8.4 * 1048576.0), "312 из 590 МБ · 8,4 МБ/с · ещё 33 с");
        assert_eq!(speed(1 << 20, 5 << 20, 0.0), "1,0 из 5,0 МБ");
        assert_eq!(speed(0, 100 << 20, 512.0 * 1024.0), "0 из 100 МБ · 512 КБ/с · ещё 3 мин");
    }

    #[test]
    fn net_mirrors_and_words() {
        assert_eq!(
            mirror("https://launchermeta.mojang.com/v1/a").as_deref(),
            Some("https://piston-meta.mojang.com/v1/a")
        );
        assert_eq!(mirror("https://repo1.maven.org/x"), None);
        assert!(net_error("u", "invalid peer certificate: UnknownIssuer").starts_with("проверь дату"));
        assert!(net_error("u", "Dns Failed: x").contains("DNS"));
        assert!(tls().is_ok());
    }

    #[test]
    fn platform_not_windows_elsewhere() {
        if !cfg!(windows) {
            assert!(!java_platform().starts_with("windows"));
        }
        assert_eq!(os_name() == "windows", cfg!(windows));
    }

    #[test]
    fn part_names_differ() {
        let (a, b) = (part(Path::new("bin/java.dll")), part(Path::new("bin/java.exe")));
        assert_ne!(a, b);
        assert!(a.parent() == b.parent() && a.to_string_lossy().starts_with("bin/java.dll."));
    }

    #[test]
    fn stamp_fresh_rules() {
        let now = 1_000_000;
        assert!(stamp_fresh(now, now));
        assert!(stamp_fresh(now - STAMP_MAX_AGE + 1, now));
        assert!(!stamp_fresh(now - STAMP_MAX_AGE, now));
        // часы уходили вперёд: проверка «из будущего» не годится
        assert!(stamp_fresh(now + STAMP_FUTURE_SLACK, now));
        assert!(!stamp_fresh(now + STAMP_FUTURE_SLACK + 1, now));
        assert!(!stamp_fresh(now + 30 * 24 * 3600, now));
    }

    /// Всё про общий STAMPS — в одном тесте (тесты идут в потоках параллельно).
    #[test]
    fn stamps_recheck_and_merge() {
        use std::io::Write;
        let root = tmp("stamps");
        std::fs::create_dir_all(root.join("assets")).unwrap();
        let a = root.join("assets").join("a.json");
        let b = root.join("assets").join("b.bin");
        std::fs::write(&a, b"{\"objects\":{}}").unwrap();
        std::fs::write(&b, vec![7u8; 1000]).unwrap();
        let ha = sha1_file(&a).unwrap();
        let hb = sha1_file(&b).unwrap();

        // 1. полная проверка → штамп; второй раз — по штампу (в список later)
        stamps_load(&root);
        let ma = std::fs::metadata(&a).unwrap();
        assert!(sha1_ok(&a, &ma, &ha));
        assert!(sha1_ok(&b, &std::fs::metadata(&b).unwrap(), &hb));
        stamps_save();
        stamps_load(&root);
        assert!(sha1_ok(&a, &ma, &ha));
        assert_eq!(STAMPS.lock().unwrap().as_ref().unwrap().later.len(), 1);

        // 2. испорчен с тем же размером и временем — по штампу «верен»; recheck находит и выкидывает
        let mut bytes = std::fs::read(&a).unwrap();
        bytes[0] = b'x';
        let f = std::fs::OpenOptions::new().write(true).open(&a).unwrap();
        (&f).write_all(&bytes).unwrap();
        f.set_modified(ma.modified().unwrap()).unwrap();
        drop(f);
        let ma2 = std::fs::metadata(&a).unwrap();
        assert_eq!(mtime_ms(&ma2), mtime_ms(&ma));
        let (n, bad) = recheck_later();
        assert_eq!((n, bad.len()), (1, 1));
        stamps_load(&root);
        assert!(!STAMPS.lock().unwrap().as_ref().unwrap().map.contains_key("assets/a.json"));
        assert!(!sha1_ok(&a, &ma2, &ha), "после recheck — полная проверка");

        // 3. два процесса: чужое удаление не воскресает
        std::fs::write(&a, b"{\"objects\":{}}").unwrap();
        stamps_load(&root);
        assert!(STAMPS.lock().unwrap().as_ref().unwrap().map.contains_key("assets/b.bin"));
        std::fs::write(root.join(STAMP_FILE), "").unwrap();
        assert!(sha1_ok(&a, &std::fs::metadata(&a).unwrap(), &ha));
        stamps_save();
        let disk = stamps_parse(&std::fs::read_to_string(root.join(STAMP_FILE)).unwrap());
        assert!(disk.contains_key("assets/a.json") && !disk.contains_key("assets/b.bin"));
        assert!(std::fs::read_dir(&root).unwrap().all(|e| !e.unwrap().file_name().to_string_lossy().ends_with(".part")));

        // 4. штамп «из будущего» не принимается — полная проверка (later пуст)
        let fut = format!("{}\t{}\t{ha}\t{}\tassets/a.json\n", std::fs::metadata(&a).unwrap().len(), mtime_ms(&std::fs::metadata(&a).unwrap()), now_secs() + 3600);
        std::fs::write(root.join(STAMP_FILE), fut).unwrap();
        stamps_load(&root);
        assert!(sha1_ok(&a, &std::fs::metadata(&a).unwrap(), &ha));
        assert!(STAMPS.lock().unwrap().as_ref().unwrap().later.is_empty());

        // 5. Job: мелкие данные — по размеру, код — всегда полностью
        let small = Job { url: String::new(), path: b.clone(), sha1: Some("0".repeat(40)), size: Some(1000), stamp: true };
        assert!(small.ok(), "мелкий ресурс — по размеру");
        let code = Job { stamp: false, ..small };
        assert!(!code.ok(), "код — по sha1");

        // 6. verify без run() — уходит в фон при удалении
        stamps_load(&root);
        stamps_save();
        stamps_load(&root);
        assert!(sha1_ok(&a, &std::fs::metadata(&a).unwrap(), &ha));
        assert!(sha1_ok(&a, &std::fs::metadata(&a).unwrap(), &ha));
        let p: Shared = Arc::new(Mutex::new(Progress::default()));
        drop(VerifyLater { p: Some(p) });
        let t0 = std::time::Instant::now();
        while !STAMPS.lock().unwrap().as_ref().unwrap().later.is_empty() && t0.elapsed().as_secs() < 5 {
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        assert!(STAMPS.lock().unwrap().as_ref().unwrap().later.is_empty());

        // 7. distrust стирает штамп и отметки Java
        let paths = Paths { root: root.join("r") };
        let j = paths.java_dir("java-runtime-epsilon");
        std::fs::create_dir_all(&j).unwrap();
        for f in [j.join(".ok"), j.join(".manifest.json"), paths.sys().join(STAMP_FILE)] {
            std::fs::write(f, "x").unwrap();
        }
        distrust(&paths);
        assert!(!j.join(".ok").exists() && !j.join(".manifest.json").exists() && !paths.sys().join(STAMP_FILE).exists());
        let _ = std::fs::remove_dir_all(&root);
    }
}
