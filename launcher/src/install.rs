//! Установка и запуск: Java 8 (Mojang jre-legacy), Minecraft 1.8.9, библиотеки, ресурсы, OptiFine.

use serde_json::Value;
use std::collections::VecDeque;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

pub type Res<T> = Result<T, String>;

/// режимы на 1.21.11 в том же окне (docs/DUAL.md)
#[path = "dual.rs"]
pub mod dual;

const VERSION: &str = "1.8.9";
const MANIFEST: &str = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
const JAVA_ALL: &str =
    "https://launchermeta.mojang.com/v1/products/java-runtime/2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json";
const MAVEN: &str = "https://repo1.maven.org/maven2/";
/// ASM 9 — для нашего загрузчика модов (правка байткода).
const LOADER_LIBS: [(&str, &str); 2] = [
    ("org/ow2/asm/asm/9.8/asm-9.8.jar", "dc19ecb3f7889b7860697215cae99c0f9b6f6b4b"),
    ("org/ow2/asm/asm-tree/9.8/asm-tree-9.8.jar", "018419ca5b77a2f81097c741e7872e6ab8d2f40d"),
];
/// Наш загрузчик модов (собирается build-loader.ps1), вшит в лаунчер.
const LOADER_JAR: &[u8] = include_bytes!("../assets/mc189-loader.jar");
pub const LOADER_MAIN: &str = "mc189.loader.Main";
/// Свежая версия, из которой взяты новые блоки (loader/tools/make_modern_blocks.py): лаунчер берёт из её
/// client.jar только текстуры блоков и кладёт их папкой в classpath. Сами файлы Mojang мы не раздаём.
const MODERN: (&str, &str, &str) = (
    "26.3",
    "https://piston-data.mojang.com/v1/objects/e877b6a07acd633fb3bb475002175cec036e7b87/client.jar",
    "e877b6a07acd633fb3bb475002175cec036e7b87",
);
const OFFHAND_SHA1: &str = "ba2df812c2d12e0219c489c4cd9a5e1f0760f5bd";
const OFFHAND_ASSETS: [(&str, &str); 2] = [
    ("assets/minecraft/textures/gui/sprites/hud/hotbar_offhand_left.png", "assets/minecraft/textures/gui/mc189_offhand_hud.png"),
    ("assets/minecraft/textures/gui/sprites/container/slot/shield.png", "assets/minecraft/textures/gui/mc189_offhand_slot.png"),
];

/// Что видит окно лаунчера.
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
    let mut g = p.lock().unwrap();
    g.log.push(s.clone());
    g.status = s;
    g.done = 0;
    g.total = 0;
}

pub fn log(p: &Shared, s: impl Into<String>) {
    p.lock().unwrap().log.push(s.into());
}

/// Один на все запросы. Корневые сертификаты — вшитые и из Windows: антивирус с проверкой HTTPS подменяет сертификат
/// своим, и знает его только Windows (с одними вшитыми у таких игроков не качалось ничего).
pub fn agent() -> ureq::Agent {
    static A: std::sync::OnceLock<ureq::Agent> = std::sync::OnceLock::new();
    A.get_or_init(|| {
        let sec = std::time::Duration::from_secs;
        let b = ureq::AgentBuilder::new().timeout_connect(sec(15)).timeout_read(sec(60));
        match tls() {
            Ok(t) => b.tls_config(Arc::new(t)).build(),
            Err(_) => b.build(),
        }
    })
    .clone()
}

fn tls() -> Result<rustls::ClientConfig, rustls::Error> {
    let mut roots = rustls::RootCertStore { roots: webpki_roots::TLS_SERVER_ROOTS.to_vec() };
    roots.add_parsable_certificates(rustls_native_certs::load_native_certs().certs);
    Ok(rustls::ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
        .with_safe_default_protocol_versions()?
        .with_root_certificates(roots)
        .with_no_client_auth())
}

/// Тот же файл на другом адресе Mojang: у части игроков один из них не открывается.
fn mirror(url: &str) -> Option<String> {
    const A: &str = "https://launchermeta.mojang.com/";
    const B: &str = "https://piston-meta.mojang.com/";
    url.strip_prefix(A).map(|r| format!("{B}{r}")).or_else(|| url.strip_prefix(B).map(|r| format!("{A}{r}")))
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
    get_json_from(&[Some(url.to_string()), mirror(url)].into_iter().flatten().collect::<Vec<_>>())
}

/// Адреса по очереди, три круга.
fn get_json_from(urls: &[String]) -> Res<Value> {
    let mut first = None;
    for i in 0..3u64 {
        std::thread::sleep(std::time::Duration::from_millis(700 * i));
        for url in urls {
            let r = agent().get(url).call().map_err(|e| e.to_string()).and_then(|r| r.into_json().map_err(|e| e.to_string()));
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
    let data = std::fs::read(path).ok()?;
    Some(sha1_smol::Sha1::from(&data).digest().to_string())
}

// ---------- штамп проверенных файлов (docs/FAST-START.md З3) ----------
//
// Полная sha1 всех крупных ресурсов при каждом «Играть» — ~0,2 с (на холодном диске 1–2 с). Файл ресурсов, который уже
// прошёл полную sha1, записывается в штамп (размер, время изменения, ожидаемая sha1, когда проверен). Пока размер и
// время те же, а sha1 в описании Mojang не менялась, файл при запуске не читается; полная проверка таких файлов идёт
// фоном после запуска игры (`verify_later` / `Installed::verify`) или сразу, если установка упала: испорченный выпадает
// из штампа и скачивается заново. Старше суток или «из будущего» (часы уходили вперёд) — проверка сразу. Только данные
// (ресурсы и их индекс): код — client.jar, библиотеки — проверяется полной sha1 каждый запуск (загрузчик классов
// подписи не проверяет, подменённый jar не должен запуститься ни разу).
// Тот же файл пишут MC189-Launcher.jar и Cadance (ключ — путь от корня через «/»), иногда одновременно: при записи
// свежий файл с диска сливается со своими изменениями (свои записи и удаления поверх, чужие удаления не воскрешаем).

const STAMP_FILE: &str = "verified-v1.txt";
/// старше — полная проверка при запуске, без доверия штампу
const STAMP_MAX_AGE: u64 = 24 * 3600;
/// «когда проверен» позже текущего времени больше чем на это — штамп не годится
const STAMP_FUTURE_SLACK: u64 = 300;

type StampMap = std::collections::HashMap<String, (u64, u128, String, u64)>;

#[derive(Default)]
struct Stamps {
    root: PathBuf,
    /// ключ — путь от корня через «/»: (размер, время изменения мс, sha1, когда проверен — с от 1970)
    map: StampMap,
    /// изменённые и удалённые этим процессом с последней записи
    touched: std::collections::HashSet<String>,
    removed: std::collections::HashSet<String>,
    /// приняты по штампу — проверить полностью после запуска
    later: Vec<(PathBuf, String)>,
}

static STAMPS: Mutex<Option<Stamps>> = Mutex::new(None);

fn now_secs() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

/// Проверка в момент `at` ещё годится в момент `now`: не старше суток и не из будущего.
fn stamp_fresh(at: u64, now: u64) -> bool {
    at <= now + STAMP_FUTURE_SLACK && now.saturating_sub(at) < STAMP_MAX_AGE
}

fn mtime_ms(m: &std::fs::Metadata) -> u128 {
    m.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_millis()).unwrap_or(0)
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

/// Прочитать штамп (в начале install).
fn stamps_load(root: &Path) {
    let map = std::fs::read_to_string(root.join(STAMP_FILE)).map(|t| stamps_parse(&t)).unwrap_or_default();
    *STAMPS.lock().unwrap() = Some(Stamps { root: root.to_path_buf(), map, ..Default::default() });
}

/// Записать штамп, если менялся: свежий файл с диска + свои изменения, через временный файл со своим именем.
fn stamps_save() {
    static TMP: AtomicUsize = AtomicUsize::new(0);
    let mut g = STAMPS.lock().unwrap();
    let Some(s) = g.as_mut().filter(|s| !s.touched.is_empty() || !s.removed.is_empty()) else { return };
    let f = s.root.join(STAMP_FILE);
    let mut disk = std::fs::read_to_string(&f).map(|t| stamps_parse(&t)).unwrap_or_default();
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
    let tmp = s.root.join(format!("{STAMP_FILE}.{}-{}.part", std::process::id(), TMP.fetch_add(1, Ordering::Relaxed)));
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
    s.map.insert(k.clone(), (m.len(), mtime_ms(&m), sha1.to_string(), now_secs()));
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
                    if *sz == m.len() && *mt == mtime_ms(m) && h == sha1 && stamp_fresh(*at, now_secs()) {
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

/// Полная проверка файлов, принятых по штампу: испорченные — из штампа вон. Возвращает (проверено, испорченные).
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
            // проверено заново — срок штампа отсчитывается с этого раза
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

/// Полная проверка файлов, принятых при запуске по штампу (фоном, после запуска игры). Испорченные — из штампа вон:
/// при следующем запуске они скачаются заново. Возвращает (проверено, испорчено).
pub fn verify_later(p: &Shared) -> (usize, usize) {
    let (n, bad) = recheck_later();
    for b in &bad {
        log(p, format!("Файл повреждён: {} — при следующем запуске скачается заново. Перезапусти игру.", b.display()));
    }
    (n, bad.len())
}

/// Обязательная фоновая проверка после запуска игры (поле `Installed::verify`). `run()` — проверить сейчас; если
/// вызывающий (например, Cadance) её не позвал, проверка сама уходит в фоновый поток, когда `Installed` удаляется
/// (это после запуска Java: `command()` берёт `&Installed`).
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
                verify_later(&p);
            });
        }
    }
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
        let Ok(m) = std::fs::metadata(&self.path) else { return false };
        if let Some(sz) = self.size {
            if m.len() != sz {
                return false;
            }
        }
        match &self.sha1 {
            // большие наборы (ресурсы) сверяем по размеру, jar-ы — по sha1
            Some(h) if self.size.map_or(true, |s| s > 64 * 1024) => {
                if self.stamp {
                    sha1_ok(&self.path, &m, h)
                } else {
                    sha1_file(&self.path).as_deref() == Some(h.as_str())
                }
            }
            _ => true,
        }
    }
    fn fetch(&self) -> Res<()> {
        if let Some(d) = self.path.parent() {
            std::fs::create_dir_all(d).map_err(|e| e.to_string())?;
        }
        let mut last = String::new();
        for _ in 0..3 {
            match agent().get(&self.url).call() {
                Ok(r) => {
                    let mut buf = Vec::new();
                    if let Err(e) = r.into_reader().read_to_end(&mut buf) {
                        last = e.to_string();
                        continue;
                    }
                    if let Some(h) = &self.sha1 {
                        if &sha1_smol::Sha1::from(&buf).digest().to_string() != h {
                            last = "sha1 не совпал".into();
                            continue;
                        }
                    }
                    // java.dll и java.exe качаются разом: у каждого файла свой .part (общий java.part ломал установку)
                    let tmp = part(&self.path);
                    std::fs::write(&tmp, &buf).map_err(|e| e.to_string())?;
                    std::fs::rename(&tmp, &self.path).map_err(|e| e.to_string())?;
                    if let (Some(h), true) = (&self.sha1, self.stamp) {
                        stamp_ok(&self.path, h); // sha1 только что сверена по скачанным байтам
                    }
                    return Ok(());
                }
                Err(e) => last = e.to_string(),
            }
        }
        Err(net_error(&self.url, &last))
    }
}

/// Временный файл рядом с path: полное имя + номер процесса и счётчик (как в jar-лаунчере).
fn part(path: &Path) -> PathBuf {
    static N: AtomicUsize = AtomicUsize::new(0);
    let mut s = path.as_os_str().to_owned();
    s.push(format!(".{}-{}.part", std::process::id(), N.fetch_add(1, Ordering::Relaxed)));
    PathBuf::from(s)
}

/// Качает список файлов в 16 потоков (уже скачанные пропускает).
fn download_all(p: &Shared, what: &str, jobs: Vec<Job>) -> Res<()> {
    // в индексе ресурсов один и тот же файл встречается под разными именами — качаем его один раз
    let mut seen = std::collections::HashSet::new();
    let jobs: Vec<Job> = jobs.into_iter().filter(|j| seen.insert(j.path.clone()) && !j.ok()).collect();
    if jobs.is_empty() {
        return Ok(());
    }
    {
        let mut g = p.lock().unwrap();
        g.status = format!("{what}: 0/{}", jobs.len());
        g.log.push(format!("{what}: скачиваю {} файлов", jobs.len()));
        g.done = 0;
        g.total = jobs.len();
    }
    let total = jobs.len();
    let queue = Arc::new(Mutex::new(VecDeque::from(jobs)));
    let done = Arc::new(AtomicUsize::new(0));
    let err: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
    let mut hs = Vec::new();
    for _ in 0..16 {
        let (q, d, e, p, what) = (queue.clone(), done.clone(), err.clone(), p.clone(), what.to_string());
        hs.push(std::thread::spawn(move || loop {
            let Some(j) = q.lock().unwrap().pop_front() else { break };
            if let Err(x) = j.fetch() {
                *e.lock().unwrap() = Some(x);
                break;
            }
            let n = d.fetch_add(1, Ordering::Relaxed) + 1;
            let mut g = p.lock().unwrap();
            g.done = n;
            g.status = format!("{what}: {n}/{total}");
        }));
    }
    for h in hs {
        let _ = h.join();
    }
    let e = err.lock().unwrap().take();
    match e {
        Some(e) => Err(e),
        None => Ok(()),
    }
}

pub struct Paths {
    pub root: PathBuf,
}

impl Paths {
    pub fn new() -> Self {
        let base = std::env::var("LOCALAPPDATA").map(PathBuf::from).unwrap_or_else(|_| PathBuf::from("."));
        Self { root: base.join("MC189") }
    }
    pub fn game(&self) -> PathBuf {
        self.root.join("game")
    }
    pub fn libs(&self) -> PathBuf {
        self.root.join("libraries")
    }
    pub fn assets(&self) -> PathBuf {
        self.root.join("assets")
    }
    pub fn version_dir(&self) -> PathBuf {
        self.root.join("versions").join(VERSION)
    }
    pub fn natives(&self) -> PathBuf {
        self.version_dir().join("natives")
    }
    pub fn java_dir(&self, component: &str) -> PathBuf {
        self.root.join("runtime").join(component)
    }
    pub fn loader_jar(&self) -> PathBuf {
        self.libs().join("mc189").join("mc189-loader.jar")
    }
    pub fn optifine_dir(&self) -> PathBuf {
        self.root.join("optifine")
    }
}

fn str_of<'a>(v: &'a Value, k: &str) -> Res<&'a str> {
    v[k].as_str().ok_or_else(|| format!("нет поля {k}"))
}

// ---------- Java 8 ----------

/// Компонент Java у Mojang: 25 → java-runtime-epsilon, 8 → jre-legacy.
pub fn java_component(major: u32) -> &'static str {
    if major == 8 { "jre-legacy" } else { "java-runtime-epsilon" }
}

fn install_java(p: &Shared, paths: &Paths, major: u32) -> Res<PathBuf> {
    let comp = java_component(major);
    let jdir = paths.java_dir(comp);
    let javaw = jdir.join("bin").join("javaw.exe");
    let marker = jdir.join(".ok");
    if javaw.exists() && marker.exists() {
        return Ok(javaw);
    }
    let what = format!("Java {major}");
    status(p, format!("{what}: получаю список файлов"));
    let all = get_json(JAVA_ALL)?;
    let murl = all["windows-x64"][comp][0]["manifest"]["url"]
        .as_str()
        .ok_or(format!("нет {comp} для windows-x64"))?
        .to_string();
    let man = get_json(&murl)?;
    let files = man["files"].as_object().ok_or("пустой манифест Java")?;
    let mut jobs = Vec::new();
    for (rel, f) in files {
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
    if !javaw.exists() {
        return Err("после скачивания нет javaw.exe".into());
    }
    std::fs::write(&marker, b"ok").ok();
    Ok(javaw)
}

// ---------- Minecraft ----------

fn rules_allow(lib: &Value) -> bool {
    let Some(rules) = lib["rules"].as_array() else { return true };
    let mut allow = false;
    for r in rules {
        let os_ok = match r["os"]["name"].as_str() {
            None => true,
            Some(n) => n == "windows",
        };
        if os_ok {
            allow = r["action"].as_str() == Some("allow");
        }
    }
    allow
}

pub struct Installed {
    pub java: PathBuf,
    pub java_major: u32,
    pub log_config: Option<(String, PathBuf)>,
    pub classpath: Vec<PathBuf>,
    pub client_jar: PathBuf,
    pub version: Value,
    pub optifine: Option<PathBuf>,
    /// режимы на 1.21.11: строки onewindow.txt; пусто — без них
    pub dual: Vec<String>,
    /// папка с текстурами блоков новой версии (в classpath)
    pub modern: Option<PathBuf>,
    /// полная проверка файлов, принятых по штампу: `inst.verify.run()` после запуска игры, иначе — сама фоном,
    /// когда `Installed` удалится
    pub verify: VerifyLater,
}

/// Карта «текстура 1.8.9 = текстура 26.3» (loader/tools/make_retexture_map.py): старые ванильные блоки получают новые текстуры.
const RETEXTURE: &str = include_str!("../assets/retexture.txt");
/// Загрузчик и списки этого запуска: из обновления с хоста (update.rs) или вшитые.
static FRESH: std::sync::Mutex<Option<Fresh>> = std::sync::Mutex::new(None);

#[derive(Clone)]
struct Fresh {
    loader: Option<std::sync::Arc<Vec<u8>>>,
    retexture: Option<String>,
    modern_sounds: Option<String>,
}

fn retexture() -> String {
    FRESH.lock().unwrap().as_ref().and_then(|f| f.retexture.clone()).unwrap_or_else(|| RETEXTURE.to_string())
}

fn modern_sounds() -> String {
    FRESH.lock().unwrap().as_ref().and_then(|f| f.modern_sounds.clone()).unwrap_or_else(|| MODERN_SOUNDS.to_string())
}

/// Обновления с нашего хоста (docs/CLIENT-UPDATES.md): подписанный список → свежие загрузчик и списки. Любая
/// ошибка — в журнал, играем на вшитом.
fn check_updates(p: &Shared, paths: &Paths) {
    status(p, "Обновления клиента");
    let mut fresh = Fresh { loader: None, retexture: None, modern_sounds: None };
    // выключены (CADANCE_UPD=0, проверки свежей сборки) — только вшитое, без сохранённого выпуска
    if crate::update::base().is_none() {
        log(p, "Обновления клиента выключены (CADANCE_UPD=0) — играю на вшитом");
        *FRESH.lock().unwrap() = Some(fresh);
        return;
    }
    let m = match crate::update::fetch(&paths.root) {
        Ok(m) => Ok(m),
        Err(e) => match crate::update::cached(&paths.root) {
            Some(m) => {
                log(p, format!("Обновления клиента: {e} — беру последний принятый выпуск {}", m.seq));
                Ok(m)
            }
            None => Err(e),
        },
    };
    match m {
        Ok(m) => {
            let mut got = Vec::new();
            match crate::update::file(&paths.root, &m, "loader") {
                Ok(Some(b)) => {
                    got.push("загрузчик");
                    fresh.loader = Some(std::sync::Arc::new(b));
                }
                Ok(None) => {}
                Err(e) => log(p, format!("Обновление загрузчика: {e} — беру вшитый")),
            }
            for (name, slot) in [("retexture", &mut fresh.retexture), ("modern_sounds", &mut fresh.modern_sounds)] {
                match crate::update::file(&paths.root, &m, name) {
                    Ok(Some(b)) => match String::from_utf8(b) {
                        Ok(t) => {
                            got.push(name);
                            *slot = Some(t);
                        }
                        Err(_) => log(p, format!("Обновление {name}: не текст — беру вшитый")),
                    },
                    Ok(None) => {}
                    Err(e) => log(p, format!("Обновление {name}: {e} — беру вшитый")),
                }
            }
            log(p, format!("Обновления клиента: выпуск {}{}", m.seq, if got.is_empty() { String::new() } else { format!(" ({})", got.join(", ")) }));
        }
        Err(e) => log(p, format!("Обновления клиента: {e} — играю на вшитом")),
    }
    *FRESH.lock().unwrap() = Some(fresh);
}
/// Звуки блоков свежей версии (loader/tools/make_modern_sounds.py): «sha1 размер путь» — качаем с серверов Mojang.
const MODERN_SOUNDS: &str = include_str!("../assets/modern_sounds.txt");

fn fnv(s: &str) -> String {
    let mut h: u32 = 0x811c9dc5;
    for b in s.bytes() {
        h = (h ^ b as u32).wrapping_mul(0x01000193);
    }
    format!("{h:08x}")
}

/// Звуки блоков 26.3 в dir/assets/mc189s/sounds (пак Mc189ModernPack загрузчика). Отметка .sounds — хэш списка.
fn install_modern_sounds(p: &Shared, dir: &Path) -> Res<()> {
    let mark = dir.join(".sounds");
    let list = modern_sounds();
    let want = fnv(&list);
    if std::fs::read_to_string(&mark).ok().as_deref() == Some(want.as_str()) {
        return Ok(());
    }
    let base = dir.join("assets/mc189s/sounds");
    let mut jobs = Vec::new();
    for line in list.lines().map(str::trim).filter(|l| !l.is_empty() && !l.starts_with('#')) {
        let mut it = line.splitn(3, ' ');
        let (Some(h), Some(size), Some(path)) = (it.next(), it.next(), it.next()) else { continue };
        if h.len() != 40 || path.contains("..") || path.contains('\\') || path.starts_with('/') {
            continue;
        }
        jobs.push(Job {
            url: format!("https://resources.download.minecraft.net/{}/{h}", &h[..2]),
            path: base.join(format!("{path}.ogg")),
            sha1: Some(h.to_string()),
            size: size.parse().ok(),
            stamp: true,
        });
    }
    let n = jobs.len();
    download_all(p, "Звуки блоков 26.3", jobs)?;
    std::fs::write(&mark, want).map_err(|e| e.to_string())?;
    log(p, format!("Звуки блоков 26.3: {n} файлов"));
    Ok(())
}

/// FNV-1a от карты: попадает в .done, чтобы при смене карты уже установленные текстуры распаковались заново.
fn retexture_hash() -> String {
    let mut h: u32 = 0x811c9dc5;
    for b in retexture().bytes() {
        h = (h ^ b as u32).wrapping_mul(0x01000193);
    }
    format!("{h:08x}")
}

/// Текстуры блоков новой версии: один раз скачать её client.jar, достать textures/block/* и textures/item/*, jar удалить.
fn install_modern(p: &Shared, paths: &Paths) -> Res<PathBuf> {
    let (ver, url, sha1) = MODERN;
    let dir = paths.root.join("modern").join(ver);
    let mark = dir.join(".done");
    let want = format!("{sha1}+{}+items1+chest1", retexture_hash());
    if std::fs::read_to_string(&mark).ok().as_deref() == Some(want.as_str()) {
        // значки второй руки — не повод не запустить игру: без них слот рисуется без подложки
    if let Err(e) = install_offhand_assets(p, paths, &dir) {
        log(p, format!("Значки второй руки не установлены ({e}) — игра запустится без них"));
    }
        if let Err(e) = install_modern_sounds(p, &dir) {
            log(p, format!("Звуки блоков 26.3 не скачаны ({e}) — у новых блоков будут обычные звуки"));
        }
        return Ok(dir);
    }
    let jar = paths.root.join("modern").join(format!("{ver}-client.jar"));
    download_all(p, &format!("Блоки {ver}"), vec![Job { url: url.into(), path: jar.clone(), sha1: Some(sha1.into()), size: None, stamp: false }])?;
    status(p, &format!("Блоки {ver}: текстуры"));
    let f = std::fs::File::open(&jar).map_err(|e| e.to_string())?;
    let mut z = zip::ZipArchive::new(f).map_err(|e| e.to_string())?;
    let mut n = 0;
    for i in 0..z.len() {
        let mut e = z.by_index(i).map_err(|e| e.to_string())?;
        let name = e.name().to_string();
        if !(name.starts_with("assets/minecraft/textures/block/") || name.starts_with("assets/minecraft/textures/item/") || name.starts_with("assets/minecraft/textures/entity/chest/")) ||!(name.ends_with(".png") || name.ends_with(".mcmeta")) || name.contains("..") {
            continue;
        }
        let out = dir.join(&name);
        std::fs::create_dir_all(out.parent().unwrap()).map_err(|e| e.to_string())?;
        let mut b = Vec::new();
        e.read_to_end(&mut b).map_err(|e| e.to_string())?;
        std::fs::write(&out, b).map_err(|e| e.to_string())?;
        n += 1;
    }
    // Старые имена (1.8.9) → новые картинки: игра берёт textures/blocks/<старое>.png из classpath раньше client.jar.
    let (blocks, new) = (dir.join("assets/minecraft/textures/blocks"), dir.join("assets/minecraft/textures/block"));
    std::fs::create_dir_all(&blocks).map_err(|e| e.to_string())?;
    let mut r = 0;
    let map = retexture();
    for line in map.lines().map(str::trim).filter(|l| !l.is_empty() && !l.starts_with('#')) {
        let Some((old, newn)) = line.split_once('=') else { continue };
        if old.contains(['/', '\\']) || newn.contains(['/', '\\']) || old.contains("..") || newn.contains("..") {
            continue;
        }
        if std::fs::copy(new.join(format!("{newn}.png")), blocks.join(format!("{old}.png"))).is_err() {
            continue;
        }
        let meta = new.join(format!("{newn}.png.mcmeta"));
        // .mcmeta — только с анимацией (у старой текстуры других разделов не было, чужие разделы игре не нужны)
        if std::fs::read_to_string(&meta).map_or(false, |t| t.contains("\"animation\"")) {
            let _ = std::fs::copy(&meta, blocks.join(format!("{old}.png.mcmeta")));
        }
        r += 1;
    }
    std::fs::write(&mark, want).map_err(|e| e.to_string())?;
    let _ = std::fs::remove_file(&jar);
    p.lock().unwrap().log.push(format!("Блоки {ver}: {n} текстур, {r} заменяют старые"));
    // значки второй руки — не повод не запустить игру: без них слот рисуется без подложки
    if let Err(e) = install_offhand_assets(p, paths, &dir) {
        log(p, format!("Значки второй руки не установлены ({e}) — игра запустится без них"));
    }
    if let Err(e) = install_modern_sounds(p, &dir) {
        log(p, format!("Звуки блоков 26.3 не скачаны ({e}) — у новых блоков будут обычные звуки"));
    }
    Ok(dir)
}

fn install_offhand_assets(p: &Shared, paths: &Paths, dir: &Path) -> Res<()> {
    let mark = dir.join(".offhand-1.21.11");
    if std::fs::read_to_string(&mark).ok().as_deref() == Some(OFFHAND_SHA1)
        && OFFHAND_ASSETS.iter().all(|(_, target)| dir.join(target).is_file()) { return Ok(()); }
    let jar = paths.root.join("modern").join("1.21.11-client.jar");
    let url = format!("https://piston-data.mojang.com/v1/objects/{OFFHAND_SHA1}/client.jar");
    download_all(p, "Ресурсы 1.21.11", vec![Job { url, path: jar.clone(), sha1: Some(OFFHAND_SHA1.into()), size: None, stamp: false }])?;
    let mut z = zip::ZipArchive::new(std::fs::File::open(&jar).map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
    for (source, target) in OFFHAND_ASSETS {
        let mut entry = z.by_name(source).map_err(|e| e.to_string())?;
        let mut bytes = Vec::new();
        entry.read_to_end(&mut bytes).map_err(|e| e.to_string())?;
        let out = dir.join(target);
        std::fs::create_dir_all(out.parent().ok_or("неверный путь ресурса")?).map_err(|e| e.to_string())?;
        std::fs::write(out, bytes).map_err(|e| e.to_string())?;
    }
    drop(z);
    std::fs::write(mark, OFFHAND_SHA1).map_err(|e| e.to_string())?;
    let _ = std::fs::remove_file(jar);
    Ok(())
}

pub fn install(p: &Shared, paths: &Paths, java_major: u32) -> Res<Installed> {
    stamps_load(&paths.root);
    let mut r = install_inner(p, paths, java_major);
    if r.is_err() {
        // упало (например, не разобрать индекс ресурсов) — возможно, из-за файла, принятого по штампу: проверить такие
        // файлы полностью сейчас (фоновая проверка после запуска игры не наступит) и, если нашлись испорченные,
        // повторить уже с полной проверкой — они скачаются заново
        let (_, bad) = recheck_later();
        if !bad.is_empty() {
            log(p, format!("Файлы, принятые по штампу, испорчены ({}) — проверяю и скачиваю заново", bad.len()));
            r = install_inner(p, paths, java_major);
        }
    }
    stamps_save();
    r
}

fn install_inner(p: &Shared, paths: &Paths, java_major: u32) -> Res<Installed> {
    check_updates(p, paths);
    let java = install_java(p, paths, java_major)?;

    status(p, "Minecraft 1.8.9: описание версии");
    let vjson_path = paths.version_dir().join(format!("{VERSION}.json"));
    let version: Value = match std::fs::read(&vjson_path).ok().and_then(|b| serde_json::from_slice(&b).ok()) {
        Some(v) => v,
        None => {
            let man = get_json(MANIFEST)?;
            let url = man["versions"]
                .as_array()
                .and_then(|a| a.iter().find(|v| v["id"] == VERSION))
                .and_then(|v| v["url"].as_str())
                .ok_or("в манифесте Mojang нет 1.8.9")?
                .to_string();
            let v = get_json(&url)?;
            std::fs::create_dir_all(paths.version_dir()).map_err(|e| e.to_string())?;
            std::fs::write(&vjson_path, serde_json::to_vec_pretty(&v).unwrap()).map_err(|e| e.to_string())?;
            v
        }
    };

    let client_jar = paths.version_dir().join(format!("{VERSION}.jar"));
    let cl = &version["downloads"]["client"];
    let mut jobs = vec![Job {
        url: str_of(cl, "url")?.to_string(),
        path: client_jar.clone(),
        sha1: cl["sha1"].as_str().map(String::from),
        size: cl["size"].as_u64(),
        stamp: false,
    }];

    let mut classpath = Vec::new();
    let mut natives = Vec::new();
    for lib in version["libraries"].as_array().ok_or("нет libraries")? {
        if !rules_allow(lib) {
            continue;
        }
        let dl = &lib["downloads"];
        if let Some(a) = dl.get("artifact").filter(|a| a.is_object()) {
            let path = paths.libs().join(str_of(a, "path")?);
            classpath.push(path.clone());
            jobs.push(Job {
                url: str_of(a, "url")?.to_string(),
                path,
                sha1: a["sha1"].as_str().map(String::from),
                size: a["size"].as_u64(),
                stamp: false,
            });
        }
        if let Some(key) = lib["natives"]["windows"].as_str() {
            let key = key.replace("${arch}", "64");
            let a = &dl["classifiers"][&key];
            if a.is_object() {
                let path = paths.libs().join(str_of(a, "path")?);
                natives.push(path.clone());
                jobs.push(Job {
                    url: str_of(a, "url")?.to_string(),
                    path,
                    sha1: a["sha1"].as_str().map(String::from),
                    size: a["size"].as_u64(),
                    stamp: false,
                });
            }
        }
    }
    for (rel, sha) in LOADER_LIBS {
        jobs.push(Job { url: format!("{MAVEN}{rel}"), path: paths.libs().join(rel), sha1: Some(sha.into()), size: None, stamp: false });
    }
    // Log4Shell: конфиг логов от Mojang, в нём подстановки ${...} в сообщениях выключены
    let mut log_config = None;
    let lc = &version["logging"]["client"];
    if let (Some(arg), Some(f)) = (lc["argument"].as_str(), lc.get("file").filter(|f| f.is_object())) {
        let path = paths.assets().join("log_configs").join(str_of(f, "id")?);
        jobs.push(Job {
            url: str_of(f, "url")?.to_string(),
            path: path.clone(),
            sha1: f["sha1"].as_str().map(String::from),
            size: f["size"].as_u64(),
            stamp: false,
        });
        log_config = Some((arg.to_string(), path));
    }
    if log_config.is_none() {
        return Err("в описании версии нет конфига логов — без него игра уязвима к Log4Shell".into());
    }
    download_all(p, "Библиотеки", jobs)?;

    status(p, "Распаковка natives");
    std::fs::create_dir_all(paths.natives()).map_err(|e| e.to_string())?;
    for n in &natives {
        extract_natives(n, &paths.natives())?;
    }

    // ресурсы (звуки, языки)
    status(p, "Ресурсы: индекс");
    let ai = &version["assetIndex"];
    let id = str_of(ai, "id")?;
    let idx_path = paths.assets().join("indexes").join(format!("{id}.json"));
    let ij = Job {
        url: str_of(ai, "url")?.to_string(),
        path: idx_path.clone(),
        sha1: ai["sha1"].as_str().map(String::from),
        size: None,
        stamp: true,
    };
    if !ij.ok() || !idx_path.exists() {
        ij.fetch()?;
    }
    let index: Value = serde_json::from_slice(&std::fs::read(&idx_path).map_err(|e| e.to_string())?).map_err(|e| e.to_string())?;
    let mut jobs = Vec::new();
    for (_, o) in index["objects"].as_object().ok_or("пустой индекс ресурсов")? {
        let h = str_of(o, "hash")?;
        jobs.push(Job {
            url: format!("https://resources.download.minecraft.net/{}/{h}", &h[..2]),
            path: paths.assets().join("objects").join(&h[..2]).join(h),
            sha1: Some(h.to_string()),
            size: o["size"].as_u64(),
            stamp: true,
        });
    }
    download_all(p, "Ресурсы", jobs)?;

    // загрузчик модов: пишем вшитую копию, если она изменилась
    let lj = paths.loader_jar();
    let fresh = FRESH.lock().unwrap().as_ref().and_then(|f| f.loader.clone());
    let want: &[u8] = fresh.as_deref().map(Vec::as_slice).unwrap_or(LOADER_JAR);
    if std::fs::read(&lj).ok().as_deref() != Some(want) {
        std::fs::create_dir_all(lj.parent().unwrap()).map_err(|e| e.to_string())?;
        std::fs::write(&lj, want).map_err(|e| e.to_string())?;
    }

    let optifine = find_optifine(p, paths, &java, &client_jar);
    // без текстур новых блоков игра всё равно запустится (будут фиолетовые клетки)
    let modern = match install_modern(p, paths) {
        Ok(d) => Some(d),
        Err(e) => {
            p.lock().unwrap().log.push(format!("Текстуры новых блоков не скачались: {e}"));
            None
        }
    };
    // режимы на 1.21.11 (docs/DUAL.md): не вышло — игра всё равно запустится, только без них
    let mut classpath = classpath;
    let dual = if dual::wanted(java_major) {
        dual::install(p, paths, &mut classpath).unwrap_or_else(|e| {
            log(p, format!("Режимы на 1.21.11 недоступны: {e}"));
            Vec::new()
        })
    } else {
        Vec::new()
    };
    std::fs::create_dir_all(paths.game().join("mods")).ok();
    status(p, "Готово");
    Ok(Installed { java, java_major, log_config, classpath, client_jar, version, optifine, dual, modern, verify: VerifyLater { p: Some(p.clone()) } })
}

fn extract_natives(jar: &Path, dest: &Path) -> Res<()> {
    let f = std::fs::File::open(jar).map_err(|e| e.to_string())?;
    let mut z = zip::ZipArchive::new(f).map_err(|e| e.to_string())?;
    for i in 0..z.len() {
        let mut e = z.by_index(i).map_err(|e| e.to_string())?;
        let name = e.name().to_string();
        if name.starts_with("META-INF") || name.ends_with('/') || name.contains("..") {
            continue;
        }
        let out = dest.join(&name);
        if out.exists() {
            continue;
        }
        if let Some(d) = out.parent() {
            std::fs::create_dir_all(d).ok();
        }
        let mut buf = Vec::new();
        e.read_to_end(&mut buf).map_err(|e| e.to_string())?;
        std::fs::write(&out, buf).map_err(|e| e.to_string())?;
    }
    Ok(())
}

// ---------- OptiFine ----------

/// OptiFine нельзя раздавать самим (лицензия), поэтому берём jar, который игрок
/// скачал с optifine.net: из папки optifine лаунчера или из «Загрузок».
fn find_optifine(p: &Shared, paths: &Paths, java: &Path, client_jar: &Path) -> Option<PathBuf> {
    let dir = paths.optifine_dir();
    std::fs::create_dir_all(&dir).ok();
    let ready = dir.join("OptiFine-1.8.9-ready.jar");
    if ready.exists() {
        return Some(ready);
    }
    let is_of = |p: &Path| {
        let n = p.file_name().and_then(|n| n.to_str()).unwrap_or("").to_lowercase();
        n.starts_with("optifine") && n.contains("1.8.9") && n.ends_with(".jar") && !n.contains("ready")
    };
    let mut src = std::fs::read_dir(&dir).ok()?.flatten().map(|e| e.path()).find(|p| is_of(p));
    if src.is_none() {
        if let Ok(home) = std::env::var("USERPROFILE") {
            src = std::fs::read_dir(Path::new(&home).join("Downloads"))
                .ok()
                .and_then(|rd| rd.flatten().map(|e| e.path()).find(|p| is_of(p)));
            if let Some(s) = &src {
                let to = dir.join(s.file_name().unwrap());
                if std::fs::copy(s, &to).is_ok() {
                    log(p, format!("OptiFine взят из Загрузок: {}", s.display()));
                    src = Some(to);
                }
            }
        }
    }
    let src = match src {
        Some(s) => s,
        None => {
            log(p, "OptiFine не найден — запуск без него. Нажмите «Скачать OptiFine» внизу, скачайте файл и снова «Играть».");
            return None;
        }
    };
    // Новые сборки OptiFine хранят правки как .xdelta — их надо собрать штатным Patcher-ом.
    let needs_patch = std::fs::File::open(&src)
        .ok()
        .and_then(|f| zip::ZipArchive::new(f).ok())
        .map(|z| z.file_names().any(|n| n.ends_with(".xdelta")))
        .unwrap_or(false);
    if needs_patch {
        status(p, "OptiFine: сборка под 1.8.9");
        let mut cmd = Command::new(java.with_file_name("java.exe"));
        no_window(&mut cmd);
        let st = cmd
            .arg("-cp")
            .arg(&src)
            .arg("optifine.Patcher")
            .arg(client_jar)
            .arg(&src)
            .arg(&ready)
            .status();
        if matches!(st, Ok(s) if s.success()) && ready.exists() {
            return Some(ready);
        }
        log(p, "OptiFine Patcher не сработал — пробую jar как есть");
    }
    std::fs::copy(&src, &ready).ok()?;
    Some(ready)
}

// ---------- запуск ----------

pub fn offline_uuid(name: &str) -> String {
    let mut d = md5::compute(format!("OfflinePlayer:{name}")).0;
    d[6] = (d[6] & 0x0f) | 0x30;
    d[8] = (d[8] & 0x3f) | 0x80;
    d.iter().map(|b| format!("{b:02x}")).collect()
}

#[cfg(windows)]
pub fn no_window(c: &mut Command) {
    use std::os::windows::process::CommandExt;
    c.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
}
#[cfg(not(windows))]
pub fn no_window(_: &mut Command) {}

pub struct LaunchOpts {
    pub nick: String,
    pub server: String,
    pub ram_mb: u32,
    /// "zgc" или "g1" (только Java 25)
    pub gc: String,
    /// запись Java Flight Recorder в game/bench
    pub jfr: bool,
    /// дальность по вертикали (0 — как по горизонтали)
    pub vrd: u32,
    /// свой рендерер (docs/RENDERER.md)
    pub renderer: bool,
}

/// Путь загрузчика для -javaagent: модули с сервера смогут править методы на ходу (docs/CLIENT-MODULES.md). Не открылся бы файл или не
/// было бы в нём Premain-Class — Java не запустила бы игру, поэтому: только загрузчик, который это умеет, и только путь от папки
/// игры (в полном бывают русские буквы и «=» — с ними Java файл не находит). Иначе None: игра работает без правок.
fn hot_agent(game: &Path, jar: &Path) -> Option<String> {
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
    if up > 3 || !rel.is_ascii() || rel.contains('=') {
        return None;
    }
    let mut m = String::new();
    let mut z = zip::ZipArchive::new(std::fs::File::open(jar).ok()?).ok()?;
    std::io::Read::read_to_string(&mut z.by_name("META-INF/MANIFEST.MF").ok()?, &mut m).ok()?;
    m.contains("Premain-Class: mc189.loader.Agent").then_some(rel)
}

pub fn command(paths: &Paths, inst: &Installed, o: &LaunchOpts) -> Command {
    let (host, port) = match o.server.rsplit_once(':') {
        Some((h, p)) if p.parse::<u16>().is_ok() => (h.to_string(), p.to_string()),
        _ => (o.server.clone(), "25565".to_string()),
    };
    let mut cp: Vec<PathBuf> = vec![paths.loader_jar()];
    cp.extend(inst.modern.iter().cloned());
    for (rel, _) in LOADER_LIBS {
        cp.push(paths.libs().join(rel));
    }
    if let Some(of) = &inst.optifine {
        cp.push(of.clone());
    }
    cp.extend(inst.classpath.iter().cloned());
    cp.push(inst.client_jar.clone());
    let cp = cp.iter().map(|p| p.display().to_string()).collect::<Vec<_>>().join(";");

    let mut c = Command::new(&inst.java);
    c.current_dir(paths.game());
    // вся память сразу: Java не тратит время на расширение кучи во время игры. Без -XX:+AlwaysPreTouch: он трогал
    // каждую страницу 4,5 ГБ до старта — +1,1 с к каждому запуску (docs/FAST-START.md З1)
    if inst.dual.is_empty() {
        c.arg(format!("-Xmx{}M", o.ram_mb)).arg(format!("-Xms{}M", o.ram_mb));
    } else {
        dual::flags(&mut c, paths, o.ram_mb, &o.gc);
    }
    if inst.java_major >= 25 {
        if !inst.dual.is_empty() {
            // сборщик уже выбран: dual::flags
        } else if o.gc == "g1" {
            // G1: обычно выше средний FPS, но паузы длиннее
            c.arg("-XX:+UseG1GC").arg("-XX:MaxGCPauseMillis=10");
        } else {
            // Generational ZGC: паузы < 1 мс — меньше фризов
            c.arg("-XX:+UseZGC");
        }
        // компактные заголовки объектов (Java 25): меньше памяти и мусора
        c.arg("-XX:+UseCompactObjectHeaders");
        if o.jfr {
            let dir = paths.game().join("bench");
            std::fs::create_dir_all(&dir).ok();
            let secs = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0);
            c.arg(format!(
                "-XX:StartFlightRecording=settings=profile,maxsize=300m,dumponexit=true,filename={}",
                dir.join(format!("rec-{secs}.jfr")).display()
            ));
        }
        // старые LWJGL 2 / Netty / OptiFine лезут во внутренности JDK
        for m in ["java.base/java.lang", "java.base/java.lang.reflect", "java.base/java.nio", "java.base/sun.nio.ch", "java.base/java.util", "java.base/java.io", "java.base/java.net", "java.base/jdk.internal.misc", "java.desktop/sun.awt"] {
            c.arg("--add-opens").arg(format!("{m}=ALL-UNNAMED"));
        }
        if let Some(a) = hot_agent(&paths.game(), &paths.loader_jar()) {
            c.arg(format!("-javaagent:{a}"));
        }
        c.arg("--enable-native-access=ALL-UNNAMED").arg("--sun-misc-unsafe-memory-access=allow");
    } else {
        c.arg("-XX:+UseG1GC");
    }
    if let Some((arg, path)) = &inst.log_config {
        c.arg(arg.replace("${path}", &path.display().to_string()));
    }
    c.arg("-Dlog4j2.formatMsgNoLookups=true").arg("-Dfile.encoding=UTF-8");
    c.arg(format!("-Dmc189.vrd={}", o.vrd));
    if o.renderer {
        c.arg("-Dmc189.renderer=1");
    }
    if inst.java_major >= 25 {
        c.arg("-Dstdout.encoding=UTF-8").arg("-Dstderr.encoding=UTF-8");
    }
    c.arg(format!("-Djava.library.path={}", paths.natives().display())).arg("-cp").arg(cp);
    c.arg(LOADER_MAIN);

    let uuid = offline_uuid(&o.nick);
    if !inst.dual.is_empty() {
        dual::write_conf(paths, &inst.dual, &o.nick, &uuid);
    }
    let tmpl = inst.version["minecraftArguments"].as_str().unwrap_or("");
    for a in tmpl.split_whitespace() {
        let v = match a {
            "${auth_player_name}" => o.nick.clone(),
            "${version_name}" => format!("{VERSION}-mc189"),
            "${game_directory}" => paths.game().display().to_string(),
            "${assets_root}" => paths.assets().display().to_string(),
            "${assets_index_name}" => inst.version["assetIndex"]["id"].as_str().unwrap_or("1.8").to_string(),
            "${auth_uuid}" => uuid.clone(),
            "${auth_access_token}" => "0".into(),
            "${user_properties}" => "{}".into(),
            "${user_type}" => "legacy".into(),
            other => other.to_string(),
        };
        c.arg(v);
    }
    // сразу на наш сервер
    c.arg("--server").arg(host).arg("--port").arg(port);
    // в окне, не на весь экран: полноэкранный режим LWJGL 2 на Windows 10/11 часто даёт чёрный экран
    c.arg("--width").arg("1280").arg("--height").arg("720");
    windowed(&paths.game());
    if inst.optifine.is_some() {
        c.arg("--tweakClass").arg("optifine.OptiFineTweaker");
    }
    c
}

/// options.txt: fullscreen:false перед каждым запуском (F11 в игре по-прежнему работает).
fn windowed(game: &std::path::Path) {
    let f = game.join("options.txt");
    let Ok(t) = std::fs::read_to_string(&f) else { return };
    let n: Vec<&str> = t.lines().map(|l| if l == "fullscreen:true" { "fullscreen:false" } else { l }).collect();
    let n = n.join("
") + "
";
    if n.trim_end() != t.trim_end() {
        let _ = std::fs::write(&f, n);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn agent_path() {
        use std::io::Write;
        let d = std::env::temp_dir().join(format!("mc189-агент=1-{}", std::process::id()));
        let (game, jar) = (d.join("game"), d.join("libraries").join("mc189").join("l.jar"));
        std::fs::create_dir_all(&game).unwrap();
        std::fs::create_dir_all(jar.parent().unwrap()).unwrap();
        let make = |m: &str| {
            let mut z = zip::ZipWriter::new(std::fs::File::create(&jar).unwrap());
            z.start_file("META-INF/MANIFEST.MF", zip::write::SimpleFileOptions::default()).unwrap();
            z.write_all(m.as_bytes()).unwrap();
            z.finish().unwrap();
        };
        make("Manifest-Version: 1.0\r\n");
        assert_eq!(hot_agent(&game, &jar), None);
        make("Manifest-Version: 1.0\r\nPremain-Class: mc189.loader.Agent\r\n");
        assert_eq!(hot_agent(&game, &jar).as_deref(), Some("../libraries/mc189/l.jar"));
        assert_eq!(hot_agent(&game, &d.join("нет.jar")), None);
        std::fs::remove_dir_all(&d).unwrap();
    }


    #[test]
    fn net_mirrors_and_words() {
        assert_eq!(mirror("https://launchermeta.mojang.com/v1/a").as_deref(), Some("https://piston-meta.mojang.com/v1/a"));
        assert_eq!(mirror("https://repo1.maven.org/x"), None);
        assert!(net_error("u", "invalid peer certificate: UnknownIssuer").starts_with("проверь дату"));
        assert!(net_error("u", "Dns Failed: x").contains("DNS"));
        assert!(tls().is_ok());
    }

    /// Первый адрес мёртв — берётся второй (нужна сеть: cargo test -- --ignored).
    #[test]
    #[ignore]
    fn net_second_address() {
        assert!(get_json_from(&["https://127.0.0.1:9/x".into(), mirror(JAVA_ALL).unwrap()]).unwrap()["windows-x64"].is_object());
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
        let root = std::env::temp_dir().join(format!("mc189-stamps-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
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

        // 2. файл испорчен с тем же размером и временем — по штампу всё ещё «верен»; recheck находит и выкидывает
        let mut bytes = std::fs::read(&a).unwrap();
        bytes[0] = b'x';
        let f = std::fs::OpenOptions::new().write(true).open(&a).unwrap();
        use std::io::Write;
        (&f).write_all(&bytes).unwrap();
        f.set_modified(ma.modified().unwrap()).unwrap();
        drop(f);
        let ma2 = std::fs::metadata(&a).unwrap();
        assert_eq!(mtime_ms(&ma2), mtime_ms(&ma));
        let (n, bad) = recheck_later();
        assert_eq!((n, bad.len()), (1, 1));
        stamps_load(&root);
        assert!(!STAMPS.lock().unwrap().as_ref().unwrap().map.contains_key("assets/a.json"), "испорченный остался в штампе");
        assert!(!sha1_ok(&a, &ma2, &ha), "после recheck — полная проверка");

        // 3. два процесса: «мы» загрузили штамп с b; «другой» выкинул b и записал; мы штампуем a и пишем —
        //    b не воскресает, a — наш
        std::fs::write(&a, b"{\"objects\":{}}").unwrap();
        stamps_load(&root);
        assert!(STAMPS.lock().unwrap().as_ref().unwrap().map.contains_key("assets/b.bin"));
        std::fs::write(root.join(STAMP_FILE), "").unwrap(); // другой процесс: b испорчен, штамп пуст
        assert!(sha1_ok(&a, &std::fs::metadata(&a).unwrap(), &ha));
        stamps_save();
        let disk = stamps_parse(&std::fs::read_to_string(root.join(STAMP_FILE)).unwrap());
        assert!(disk.contains_key("assets/a.json"));
        assert!(!disk.contains_key("assets/b.bin"), "чужое удаление воскресло");
        // временных файлов не осталось
        assert!(std::fs::read_dir(&root).unwrap().all(|e| !e.unwrap().file_name().to_string_lossy().ends_with(".part")));

        // 4. Installed::verify без run() — проверка уходит в фон при удалении
        stamps_load(&root);
        assert!(sha1_ok(&a, &std::fs::metadata(&a).unwrap(), &ha));
        let p: Shared = Arc::new(Mutex::new(Progress::default()));
        drop(VerifyLater { p: Some(p) });
        let t0 = std::time::Instant::now();
        while !STAMPS.lock().unwrap().as_ref().unwrap().later.is_empty() && t0.elapsed().as_secs() < 5 {
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        assert!(STAMPS.lock().unwrap().as_ref().unwrap().later.is_empty());
        let _ = std::fs::remove_dir_all(&root);
    }
}
