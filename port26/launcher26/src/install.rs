use serde_json::Value;
use std::collections::VecDeque;

use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

pub type Res<T> = Result<T, String>;
const VERSION: &str = "26.4.1";
const MANIFEST: &str = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json";
const JAVA_ALL: &str =
    "https://launchermeta.mojang.com/v1/products/java-runtime/2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json";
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
    let data = std::fs::read(path).ok()?;
    Some(sha1_smol::Sha1::from(&data).digest().to_string())
}
pub struct Job {
    pub url: String,
    pub path: PathBuf,
    pub sha1: Option<String>,
    pub size: Option<u64>,
}
impl Job {
    fn ok(&self) -> bool {
        self.sha1.is_some() && self.sha1 == sha1_file(&self.path)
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
        let mut urls = vec![self.url.clone()];
        if let Some(m) = mirror(&self.url) {
            urls.push(m);
        }
        let buf = crate::net::get(&urls, self.size.unwrap_or(0), 1 << 30)?;
        if Some(sha1_smol::Sha1::from(&buf).digest().to_string()) != self.sha1 {
            return Err(format!("SHA1: {}", self.path.display()));
        }
        std::fs::create_dir_all(self.path.parent().unwrap()).map_err(|e| e.to_string())?;
        let tmp = part(&self.path);
        std::fs::write(&tmp, buf)
            .and_then(|_| std::fs::rename(tmp, &self.path))
            .map_err(|e| e.to_string())
    }
}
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

/// Качает список файлов в 16 потоков (уже скачанные пропускает).
fn download_all(p: &Shared, what: &str, jobs: Vec<Job>) -> Res<()> {
    // в индексе ресурсов один и тот же файл встречается под разными именами — качаем его один раз
    let mut seen = std::collections::HashSet::new();
    let jobs: Vec<Job> = jobs
        .into_iter()
        .filter(|j| seen.insert(j.path.clone()) && !j.ok())
        .collect();
    if jobs.is_empty() {
        return Ok(());
    }
    {
        let mut g = p.lock().unwrap();
        g.status = format!("{what}: 0/{}", jobs.len());
        g.log
            .push(format!("{what}: скачиваю {} файлов", jobs.len()));
        g.done = 0;
        g.total = jobs.len();
    }
    let total = jobs.len();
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
            let Some(j) = q.lock().unwrap().pop_front() else {
                break;
            };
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
        h.join().map_err(|_| "Download worker failed")?;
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
    pub fn new() -> Res<Self> {
        let base = if cfg!(target_os = "macos") {
            PathBuf::from(std::env::var_os("HOME").ok_or("HOME")?)
                .join("Library/Application Support")
        } else {
            PathBuf::from(std::env::var_os("LOCALAPPDATA").ok_or("LOCALAPPDATA")?)
        };
        Ok(Self {
            root: base.join("Cadance26"),
        })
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
    pub fn java_dir(&self, component: &str) -> PathBuf {
        self.root.join("runtime").join(component)
    }
}

fn str_of<'a>(v: &'a Value, k: &str) -> Res<&'a str> {
    v[k].as_str().ok_or_else(|| format!("нет поля {k}"))
}

// ---------- Java 8 ----------

/// Компонент Java у Mojang: 25 → java-runtime-epsilon, 8 → jre-legacy.
pub fn java_component(major: u32) -> &'static str {
    if major == 8 {
        "jre-legacy"
    } else {
        "java-runtime-epsilon"
    }
}

fn install_java(p: &Shared, paths: &Paths, major: u32) -> Res<PathBuf> {
    let comp = java_component(major);
    let jdir = paths.java_dir(comp);
    let mac = cfg!(target_os = "macos");
    let platform = match (mac, cfg!(target_arch = "aarch64")) {
        (true, true) => "mac-os-arm64",
        (true, false) => "mac-os",
        (false, true) => "windows-arm64",
        _ => "windows-x64",
    };
    let javaw = jdir.join(if mac {
        "jre.bundle/Contents/Home/bin/java"
    } else {
        "bin/javaw.exe"
    });
    let marker = jdir.join(".ok");
    if javaw.exists() && marker.exists() {
        return Ok(javaw);
    }
    let what = format!("Java {major}");
    status(p, format!("{what}: получаю список файлов"));
    let all = get_json(JAVA_ALL)?;
    let murl = all[platform][comp][0]["manifest"]["url"]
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
        return Err("после скачивания нет javaw.exe".into());
    }
    std::fs::write(&marker, b"ok").ok();
    Ok(javaw)
}

// ---------- Minecraft ----------

fn rules_allow(lib: &Value) -> bool {
    let Some(rules) = lib["rules"].as_array() else {
        return true;
    };
    let mut allow = false;
    for r in rules {
        let os_ok = match r["os"]["name"].as_str() {
            None => true,
            Some(n) => {
                n == if cfg!(target_os = "macos") {
                    "osx"
                } else {
                    "windows"
                }
            }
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

/// jvm — свои ключи Java перед -javaagent (main.rs launch_flags: -Dhonoka.auto, -Dhonoka.go, -Dhonoka.pilot).
pub fn prepare(p: &Shared, paths: &Paths, nick: &str, server: &str, jvm: &[String]) -> Res<Command> {
    // порядок: CADANCE26_LOADER, loader26.jar рядом с exe (раздача игрокам), dist сборки на этом ПК
    let near_exe = std::env::current_exe()
        .ok()
        .and_then(|e| e.parent().map(|d| d.join("loader26.jar")))
        .filter(|p| p.is_file());
    let loader = std::env::var_os("CADANCE26_LOADER")
        .map(PathBuf::from)
        .or(near_exe)
        .unwrap_or_else(|| {
            PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../loader26/dist/loader26.jar")
        });
    let loader = std::path::absolute(loader).map_err(|e| e.to_string())?;
    if !loader.is_file()
        || ["asm", "asm-tree"].iter().any(|a| {
            !loader
                .parent()
                .unwrap()
                .join(format!("lib/{a}-9.8.jar"))
                .is_file()
        })
    {
        return Err(
            "Соберите loader26 или задайте CADANCE26_LOADER (рядом нужна папка lib)".into(),
        );
    }
    let java = install_java(p, paths, 25)?;
    status(p, format!("Minecraft {VERSION}: описание версии"));
    let dir = paths.root.join("versions").join(VERSION);
    let vj = dir.join(format!("{VERSION}.json"));
    let v: Value = match std::fs::read(&vj)
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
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
    if v["id"] != VERSION || v["javaVersion"]["majorVersion"] != 25 {
        return Err("Invalid version".into());
    }
    let jar = dir.join(format!("{VERSION}.jar"));
    let cl = &v["downloads"]["client"];
    let mut jobs = vec![Job {
        url: str_of(cl, "url")?.to_string(),
        path: jar.clone(),
        sha1: cl["sha1"].as_str().map(String::from),
        size: cl["size"].as_u64(),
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
        });

        cp.push(f);
    }
    cp.push(jar);
    download_all(p, VERSION, jobs)?;

    status(p, format!("Ресурсы {VERSION}: индекс"));
    let ai = &v["assetIndex"];
    let id = str_of(ai, "id")?.to_string();
    if !id.bytes().all(|c| c.is_ascii_digit()) {
        return Err("Invalid asset index".into());
    }
    let idx = paths.assets().join("indexes").join(format!("{id}.json"));
    let ij = Job {
        url: str_of(ai, "url")?.to_string(),
        path: idx.clone(),
        sha1: ai["sha1"].as_str().map(String::from),
        size: None,
    };
    if !ij.ok() || !idx.exists() {
        ij.fetch()?;
    }
    let index: Value = serde_json::from_slice(&std::fs::read(&idx).map_err(|e| e.to_string())?)
        .map_err(|e| e.to_string())?;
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
        });
    }
    download_all(p, &format!("Ресурсы {VERSION}"), jobs)?;

    let game = paths.game();
    std::fs::create_dir_all(&game).map_err(|e| e.to_string())?;
    let mut c = Command::new(java);
    c.current_dir(&game);
    if cfg!(target_os = "macos") {
        c.arg("-XstartOnFirstThread");
    }
    c.args([
        "-Xmx4G",
        "-XX:StackShadowPages=32",
        "--enable-native-access=ALL-UNNAMED",
        "--add-exports",
        "java.base/jdk.internal.misc=ALL-UNNAMED",
    ])
    .args(jvm)
    .arg(format!("-javaagent:{}", loader.display()))
    .arg("-cp")
    .arg(std::env::join_paths(cp).map_err(|e| e.to_string())?)
    .args([
        "net.minecraft.client.main.Main",
        "--username",
        nick,
        "--version",
        VERSION,
        "--gameDir",
    ])
    .arg(game)
    .arg("--assetsDir")
    .arg(paths.assets())
    .args([
        "--assetIndex",
        &id,
        "--uuid",
        &offline_uuid(nick),
        "--accessToken",
        "0",
        "--clientId",
        "0",
        "--xuid",
        "0",
        "--versionType",
        "release",
        "--quickPlayMultiplayer",
        server,
    ]);
    Ok(c)
}
