//! Обновления Cadance 26 без перекачивания лаунчера (docs/CLIENT-UPDATES26.md). Перенос launcher/src/update.rs
//! (ветка pc/launcher-tauri) один в один; отличия: адрес `upd26/`, папка `<данные>/upd26`, загрузчик вместе с `lib/*.jar`
//! и самообновление лаунчера — здесь же (в 1.8.9 оно было в main.rs Cadance).
//!
//! На хосте (BASES): `manifest.json` — что сейчас актуально, `manifest.sig` — подпись ed25519 (hex) его байтов
//! закрытым ключом проекта (upd26-sign; открытый — PUBKEY ниже), и `files/<sha256>` — сами файлы.
//! Лаунчер: скачать список → проверить подпись → номер `seq` не меньше уже принятого (нельзя подсунуть старый
//! подписанный список) → нужные файлы из кэша `<данные>/upd26/files/<sha256>` или с хоста (проверка sha256 и размера).
//! Хост недоступен — последний принятый список (подпись проверяется снова); нет и его — вшитое в Cadance26.exe.
use ed25519_dalek::{Signature, Verifier, VerifyingKey};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

/// Открытый ключ подписи обновлений — тот же, что у 1.8.9 (закрытый — ~/.mc189-sign.key и /root/keys на сервере).
pub const PUBKEY: &str = "15579be6886c3dd438413a23baa1b2f1cd37402d30d7434b09a269b76372a8e6";
/// Сайт (docs/WEB-HOST.md); последний — прежний адрес, запасной. Между ними — зеркала из подписанного списка.
pub const BASES: [&str; 2] = ["https://mc-ru.org/upd26/", "https://node.hoka.ink:8444/cadance/upd26/"];
/// Больше не качаем (защита от подмены размера на хосте).
const MAX_FILE: u64 = 256 << 20;
/// Имена в списке: загрузчик, его библиотеки (`lib/<имя>.jar`), лаунчер для Windows.
pub const LOADER: &str = "loader26";
pub const LOADER_JAR: &str = "loader26.jar";
pub const APP: &str = "app_win26";
/// Так лаунчер называется в папке распаковщика (stub): <данные>/launcher/<хэш или b<N>>/CadanceApp26.exe.
pub const APP_EXE: &str = "CadanceApp26.exe";

// net.rs лаунчера (куски в несколько соединений, докачка, смена адреса) — тем же файлом, не копией; ему нужен
// crate::install::agent.
mod install {
    pub fn agent() -> ureq::Agent {
        super::agent()
    }
}
#[path = "../../launcher26/src/net.rs"]
#[allow(dead_code)]
pub mod net;

static AGENT: OnceLock<ureq::Agent> = OnceLock::new();

/// Свой ureq (лаунчер отдаёт install::agent() — с корнями сертификатов Windows). До первой загрузки.
pub fn set_agent(a: ureq::Agent) {
    let _ = AGENT.set(a);
}

fn agent() -> ureq::Agent {
    AGENT
        .get_or_init(|| {
            ureq::AgentBuilder::new().timeout_connect(Duration::from_secs(15)).timeout_read(Duration::from_secs(60)).build()
        })
        .clone()
}

/// Принятый список обновлений.
#[derive(Clone, Debug)]
pub struct Manifest {
    pub seq: u64,
    pub json: Value,
}

impl Manifest {
    /// Запись о файле: (sha256, размер).
    pub fn entry(&self, name: &str) -> Option<(String, u64)> {
        let e = &self.json["files"][name];
        let sha = e["sha256"].as_str()?.to_ascii_lowercase();
        (sha.len() == 64 && sha.bytes().all(|c| c.is_ascii_hexdigit())).then(|| (sha, e["size"].as_u64().unwrap_or(0)))
    }

    /// Библиотеки загрузчика: имена файлов из `lib/<имя>` (только простые имена .jar — путь из списка не выходит из папки).
    pub fn libs(&self) -> Vec<String> {
        let Some(f) = self.json["files"].as_object() else { return Vec::new() };
        let mut v: Vec<String> = f
            .keys()
            .filter_map(|k| k.strip_prefix("lib/"))
            .filter(|n| safe_name(n) && n.ends_with(".jar"))
            .map(str::to_string)
            .collect();
        v.sort();
        v
    }

    /// Номер выпуска лаунчера в списке (`app.build`).
    pub fn app_build(&self) -> Option<u64> {
        self.json["app"]["build"].as_u64()
    }

    /// Метка выпуска загрузчика (build26.txt в jar) — её же сервер ждёт в client_build26.txt.
    pub fn loader_build(&self) -> &str {
        self.json["loader_build"].as_str().unwrap_or("")
    }
}

fn safe_name(n: &str) -> bool {
    !n.is_empty() && n.len() <= 100 && !n.starts_with('.') && n.bytes().all(|c| c.is_ascii_alphanumeric() || b"._-".contains(&c))
}

/// Обновления включены (CADANCE_UPD=0 — нет).
pub fn on() -> bool {
    std::env::var("CADANCE_UPD").as_deref() != Ok("0")
}

/// Номер выпуска этого лаунчера (tools/publish_client26.py собирает с CADANCE_BUILD = номер выпуска; своя сборка — 0).
/// Он же нижний порог списка: вшитое в лаунчер не старее его.
pub fn build() -> u64 {
    option_env!("CADANCE_BUILD").and_then(|s| s.parse().ok()).unwrap_or(0)
}

/// Адрес файла. В зеркале с «{}» папок нет (выпуски GitHub) — на его место встаёт одно имя.
fn at(base: &str, path: &str) -> String {
    if base.contains("{}") {
        return base.replace("{}", path.rsplit('/').next().unwrap_or(path));
    }
    format!("{}/{path}", base.trim_end_matches('/'))
}

/// Первый адрес, с которого получилось; ошибка — все причины.
fn first<T>(bases: &[String], f: impl Fn(&str) -> Result<T, String>) -> Result<T, String> {
    let mut why = Vec::new();
    for b in bases {
        match f(b) {
            Ok(v) => return Ok(v),
            Err(e) => why.push(e),
        }
    }
    Err(if why.is_empty() { "обновления выключены (CADANCE_UPD=0)".into() } else { why.join("; ") })
}

fn get(url: &str, limit: u64) -> Result<Vec<u8>, String> {
    let r = agent().get(url).timeout(Duration::from_secs(10)).call().map_err(|e| format!("{url}: {e}"))?;
    let mut b = Vec::new();
    r.into_reader().take(limit + 1).read_to_end(&mut b).map_err(|e| format!("{url}: {e}"))?;
    if b.len() as u64 > limit {
        return Err(format!("{url}: больше {limit} байт"));
    }
    Ok(b)
}

pub fn unhex(s: &str) -> Option<Vec<u8>> {
    let s = s.trim();
    // только hex-цифры: иначе срез по байтам разрезал бы букву (не-ASCII от чужого хоста — паника вместо отказа)
    if s.len() % 2 != 0 || !s.bytes().all(|c| c.is_ascii_hexdigit()) {
        return None;
    }
    (0..s.len() / 2).map(|i| u8::from_str_radix(&s[2 * i..2 * i + 2], 16).ok()).collect()
}

pub fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

/// Подпись данных ключом key (32 байта открытого ключа).
pub fn verify_with(key: &[u8; 32], data: &[u8], sig_hex: &str) -> bool {
    let Some(sig) = unhex(sig_hex) else { return false };
    let Ok(sig) = <[u8; 64]>::try_from(sig) else { return false };
    let Ok(pk) = VerifyingKey::from_bytes(key) else { return false };
    pk.verify(data, &Signature::from_bytes(&sig)).is_ok()
}

/// Подпись списка: верна ли (открытый ключ — PUBKEY).
pub fn verify(data: &[u8], sig_hex: &str) -> bool {
    verify_with(&pubkey(), data, sig_hex)
}

fn pubkey() -> [u8; 32] {
    unhex(PUBKEY).and_then(|b| b.try_into().ok()).expect("PUBKEY")
}

fn now_secs() -> u64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0)
}

fn sha_file(p: &Path) -> Option<String> {
    std::fs::read(p).ok().map(|b| hex(&Sha256::digest(b)))
}

/// Запись файла целиком: во временный и переименование (оборванная запись не оставит полфайла).
fn put(path: &Path, b: &[u8]) {
    let tmp = path.with_extension(format!("tmp{}", std::process::id()));
    if std::fs::write(&tmp, b).is_ok() && std::fs::rename(&tmp, path).is_err() {
        let _ = std::fs::remove_file(&tmp);
    }
}

/// Проверка обновлений из двух мест сразу (самообновление и «Играть») — по очереди.
static LOCK: Mutex<()> = Mutex::new(());
/// Сборка папки загрузчика — тоже по очереди.
static LOADER_LOCK: Mutex<()> = Mutex::new(());

/// Обновления в папке данных лаунчера: `Upd::new(<данные>)` — боевые настройки (PUBKEY, адреса, порог CADANCE_BUILD).
#[derive(Clone, Debug)]
pub struct Upd {
    dir: PathBuf,
    key: [u8; 32],
    bases: Option<Vec<String>>,
    floor: u64,
}

impl Upd {
    /// root — папка данных лаунчера (%LOCALAPPDATA%\Cadance26); список и кэш — в root\upd26.
    pub fn new(root: &Path) -> Self {
        Self { dir: root.join("upd26"), key: pubkey(), bases: None, floor: build() }
    }

    /// Другой открытый ключ (проверки и upd26-sign со своим временным ключом).
    pub fn with_key(mut self, key: [u8; 32]) -> Self {
        self.key = key;
        self
    }

    /// Свои адреса вместо сайта и зеркал (проверки).
    pub fn with_bases(mut self, b: Vec<String>) -> Self {
        self.bases = Some(b);
        self
    }

    /// Свой нижний порог номера выпуска.
    pub fn with_floor(mut self, f: u64) -> Self {
        self.floor = f;
        self
    }

    pub fn dir(&self) -> &Path {
        &self.dir
    }

    pub fn verify(&self, data: &[u8], sig: &str) -> bool {
        verify_with(&self.key, data, sig)
    }

    /// Откуда качать, по очереди: CADANCE_UPD_BASE (проверки на своём HTTP; через пробел — несколько) или сайт,
    /// зеркала («mirrors» в списке m) и прежний адрес.
    fn urls(&self, m: Option<&Value>) -> Vec<String> {
        if !on() {
            return Vec::new();
        }
        if let Some(b) = &self.bases {
            return b.clone();
        }
        if let Ok(b) = std::env::var("CADANCE_UPD_BASE") {
            return b.split_whitespace().map(str::to_string).collect();
        }
        let extra = m.and_then(|m| m["mirrors"].as_array()).into_iter().flatten().filter_map(Value::as_str);
        let mut out = vec![BASES[0].to_string()];
        for b in extra.filter(|b| b.starts_with("https://")).take(4).chain([BASES[1]]) {
            if !out.iter().any(|x| x == b) {
                out.push(b.to_string());
            }
        }
        out
    }

    fn seen(&self) -> u64 {
        let f: u64 = std::fs::read_to_string(self.dir.join("seq")).ok().and_then(|s| s.trim().parse().ok()).unwrap_or(0);
        f.max(self.floor)
    }

    fn parse(&self, data: &[u8], sig: &str) -> Result<Manifest, String> {
        if !self.verify(data, sig) {
            return Err("подпись списка обновлений не сошлась — не беру".into());
        }
        let json: Value = serde_json::from_slice(data).map_err(|e| format!("список обновлений: {e}"))?;
        let seq = json["seq"].as_u64().ok_or("список обновлений: нет seq")?;
        Ok(Manifest { seq, json })
    }

    /// Последний принятый список (сохранён у игрока с подписью): без связи с хостом играем на нём, а не на вшитом.
    pub fn cached(&self) -> Option<Manifest> {
        let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let d = &self.dir;
        let m = self
            .parse(&std::fs::read(d.join("manifest.json")).ok()?, &std::fs::read_to_string(d.join("manifest.sig")).ok()?)
            .ok()?;
        (m.seq >= self.seen()).then_some(m)
    }

    /// Скачать и проверить список. Ошибка — строка для журнала (лаунчер играет на сохранённом или вшитом).
    pub fn fetch(&self) -> Result<Manifest, String> {
        let old = self.cached();
        let floor = self.seen();
        let (data, sig, m) = first(&self.urls(old.as_ref().map(|m| &m.json)), |b| {
            let data = get(&at(b, "manifest.json"), 1 << 20)?;
            let sig = String::from_utf8_lossy(&get(&at(b, "manifest.sig"), 4096)?).trim().to_string();
            let m = self.parse(&data, &sig).map_err(|e| format!("{b}: {e}"))?;
            // зеркало отстало — спросить следующее
            if m.seq < floor {
                return Err(format!("{b}: список обновлений старее принятого ({} < {floor})", m.seq));
            }
            Ok((data, sig, m))
        })?;
        let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let d = &self.dir;
        let seen = self.seen();
        if m.seq < seen {
            return Err(format!("список обновлений старее принятого ({} < {seen}) — не беру", m.seq));
        }
        let _ = std::fs::create_dir_all(d);
        // сначала список с подписью, потом номер: оборвалось посередине — номер старый, список читается заново
        put(&d.join("manifest.json"), &data);
        put(&d.join("manifest.sig"), sig.as_bytes());
        put(&d.join("seq"), m.seq.to_string().as_bytes());
        Ok(m)
    }

    /// Как check_updates в 1.8.9: свежий список, без связи — последний принятый. Второе — строка для журнала
    /// («… — беру последний принятый выпуск N»). Ошибка — играть на вшитом.
    pub fn latest(&self) -> Result<(Manifest, Option<String>), String> {
        if !on() {
            return Err("обновления выключены (CADANCE_UPD=0)".into());
        }
        let r = self.fetch();
        // отметка «проверено сейчас» — и при отказе хоста: ответ тот же (принятый список или вшитое), latest_fresh не ждёт сети
        let _ = std::fs::create_dir_all(&self.dir);
        put(&self.dir.join("checked"), now_secs().to_string().as_bytes());
        match r {
            Ok(m) => Ok((m, None)),
            Err(e) => match self.cached() {
                Some(m) => {
                    let why = format!("{e} — беру последний принятый выпуск {}", m.seq);
                    Ok((m, Some(why)))
                }
                None => Err(e),
            },
        }
    }

    /// Сколько секунд назад была последняя проверка списка (latest), None — не было или отметка «из будущего».
    pub fn checked_ago(&self) -> Option<u64> {
        let at: u64 = std::fs::read_to_string(self.dir.join("checked")).ok()?.trim().parse().ok()?;
        let now = now_secs();
        (at <= now + 60).then(|| now.saturating_sub(at))
    }

    /// Быстрый запуск (кнопка «Играть»): проверка была меньше fresh секунд назад (лаунчер проверяет при открытии) — тот же
    /// ответ без сети: принятый список (подпись проверяется снова) или «нет списка» → вшитый. Иначе — как latest().
    pub fn latest_fresh(&self, fresh: u64) -> Result<(Manifest, Option<String>), String> {
        if !on() {
            return Err("обновления выключены (CADANCE_UPD=0)".into());
        }
        if let Some(ago) = self.checked_ago().filter(|a| *a < fresh) {
            return match self.cached() {
                Some(m) => Ok((m, Some(format!("список проверен {ago} с назад — без сети")))),
                None => Err(format!("списка выпусков нет (проверено {ago} с назад) — без сети")),
            };
        }
        self.latest()
    }

    /// Файл из списка: из кэша или с хоста; sha256 проверяется всегда. None — нет в списке.
    pub fn file(&self, m: &Manifest, name: &str) -> Result<Option<Vec<u8>>, String> {
        let Some((sha, size)) = m.entry(name) else { return Ok(None) };
        let cache = self.dir.join("files");
        let path = cache.join(&sha);
        let ok = |b: &[u8]| hex(&Sha256::digest(b)) == sha && (size == 0 || b.len() as u64 == size);
        if let Ok(b) = std::fs::read(&path) {
            if ok(&b) {
                return Ok(Some(b));
            }
        }
        // кусками в несколько соединений сразу со всех адресов (net.rs); не сошлось — по одному адресу (битое зеркало)
        let bases = self.urls(Some(&m.json));
        if bases.is_empty() {
            return Err(format!("{name}: нет в кэше, обновления выключены"));
        }
        let urls: Vec<String> = bases.iter().map(|b| at(b, &format!("files/{sha}"))).collect();
        let b = match net::get(&urls, size, MAX_FILE) {
            Ok(d) if ok(&d) => d,
            _ => first(&urls, |u| {
                let d = net::get(&[u.to_string()], size, MAX_FILE)?;
                if ok(&d) {
                    Ok(d)
                } else {
                    Err(format!("{u}: {name}: sha256 не сошёлся — не беру"))
                }
            })?,
        };
        std::fs::create_dir_all(&cache).map_err(|e| e.to_string())?;
        let tmp = cache.join(format!("{sha}.part{}", std::process::id()));
        std::fs::write(&tmp, &b).map_err(|e| e.to_string())?;
        let _ = std::fs::rename(&tmp, &path);
        // старые версии того же файла не копим: оставить только упомянутые в текущем списке
        if let (Ok(rd), Some(files)) = (std::fs::read_dir(&cache), m.json["files"].as_object()) {
            let keep: Vec<String> = files.values().filter_map(|e| e["sha256"].as_str().map(str::to_ascii_lowercase)).collect();
            for e in rd.flatten() {
                let n = e.file_name().to_string_lossy().to_string();
                if n.len() == 64 && !keep.contains(&n) {
                    let _ = std::fs::remove_file(e.path());
                }
            }
        }
        Ok(Some(b))
    }

    /// Текстовый список из выпуска (как retexture/modern_sounds в 1.8.9). None — нет в списке.
    pub fn text(&self, m: &Manifest, name: &str) -> Result<Option<String>, String> {
        match self.file(m, name)? {
            Some(b) => String::from_utf8(b).map(Some).map_err(|_| format!("{name}: не текст")),
            None => Ok(None),
        }
    }

    /// Загрузчик выпуска на диске: `<данные>/upd26/loader/<id>/loader26.jar` и `lib/*.jar` рядом (Class-Path в его
    /// манифесте). Путь к jar — для -javaagent. None — в списке нет загрузчика (берётся вшитый).
    pub fn loader(&self, m: &Manifest) -> Result<Option<PathBuf>, String> {
        let Some((sha, _)) = m.entry(LOADER) else { return Ok(None) };
        let mut h = Sha256::new();
        h.update(&sha);
        for l in m.libs() {
            h.update(&l);
            h.update(m.entry(&format!("lib/{l}")).map(|e| e.0).unwrap_or_default());
        }
        let id = hex(&h.finalize())[..16].to_string();
        let base = self.dir.join("loader");
        let d = base.join(&id);
        let _g = LOADER_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        if !loader_ok(m, &d) {
            let tmp = base.join(format!("{id}.part{}", std::process::id()));
            let _ = std::fs::remove_dir_all(&tmp);
            self.put_loader(m, &tmp)?;
            // прежняя папка битая (кто-то правил руками) — заменить
            if d.exists() {
                std::fs::remove_dir_all(&d).map_err(|e| format!("{}: {e}", d.display()))?;
            }
            if let Err(e) = std::fs::rename(&tmp, &d) {
                let _ = std::fs::remove_dir_all(&tmp);
                return Err(format!("{}: {e}", d.display()));
            }
        }
        // прежние выпуски загрузчика — вон (занятые запущенной игрой останутся до следующего раза)
        if let Ok(rd) = std::fs::read_dir(&base) {
            for e in rd.flatten() {
                let n = e.file_name().to_string_lossy().to_string();
                if n != id && !n.contains(".part") && e.path().is_dir() {
                    let _ = std::fs::remove_dir_all(e.path());
                }
            }
        }
        Ok(Some(d.join(LOADER_JAR)))
    }

    /// Записать загрузчик выпуска и его lib/ в папку to.
    fn put_loader(&self, m: &Manifest, to: &Path) -> Result<(), String> {
        std::fs::create_dir_all(to.join("lib")).map_err(|e| format!("{}: {e}", to.display()))?;
        for (rel, name) in loader_files(m) {
            let b = self.file(m, &name)?.ok_or_else(|| format!("{name}: нет в списке"))?;
            let p = to.join(&rel);
            let tmp = p.with_extension("part");
            std::fs::write(&tmp, &b).and_then(|_| std::fs::rename(&tmp, &p)).map_err(|e| format!("{}: {e}", p.display()))?;
        }
        Ok(())
    }

    /// Адреса файла `files/<sha>` на всех хостах выпусков по очереди (сайт, зеркала из списка, запасной; CADANCE_UPD_BASE)
    /// — для тех, кто качает сам, по кускам и с ходом загрузки (самообновление приложения Mac, launcher26 macupd.rs).
    pub fn file_urls(&self, m: &Manifest, sha: &str) -> Vec<String> {
        self.urls(Some(&m.json)).iter().map(|b| at(b, &format!("files/{sha}"))).collect()
    }

    /// Самообновление (docs/CLIENT-UPDATES26.md): в подписанном списке выпуск лаунчера новее build — скачать его
    /// (sha256 из списка) с загрузчиком выпуска в `<base>\b<N>\` и записать `<base>\current`: Cadance26.exe при следующем
    /// запуске возьмёт его вместо вшитого. base — папка распаковщика (app_dir()). Some(N) — скачан выпуск N.
    pub fn self_update(&self, build: u64, base: &Path) -> Result<Option<u64>, String> {
        let m = self.fetch()?;
        let Some(b) = m.app_build() else { return Ok(None) };
        if b <= build {
            return Ok(None);
        }
        // этот выпуск уже не запустился у игрока (Cadance26.exe пометил) — не берём, ждём следующий
        if std::fs::read_to_string(base.join("bad")).ok().and_then(|s| s.trim().parse::<u64>().ok()).is_some_and(|x| x >= b) {
            return Ok(None);
        }
        let name = format!("b{b}");
        let dir = base.join(&name);
        let exe = dir.join(APP_EXE);
        if std::fs::read_to_string(base.join("current")).ok().is_some_and(|c| c.trim() == format!("{b} {name}")) && exe.is_file() {
            return Ok(None); // уже скачан
        }
        let Some(bytes) = self.file(&m, APP)? else { return Ok(None) };
        // загрузчик того же выпуска — рядом, как в папке распаковщика (запасной, если список потом не прочитается)
        if m.entry(LOADER).is_some() {
            self.put_loader(&m, &dir)?;
        }
        std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
        let tmp = dir.join(format!("{APP_EXE}.part"));
        if let Err(e) = std::fs::write(&tmp, &bytes).and_then(|_| std::fs::rename(&tmp, &exe)) {
            let _ = std::fs::remove_file(&tmp);
            return Err(format!("{}: {e}", exe.display()));
        }
        std::fs::write(base.join("current"), format!("{b} {name}")).map_err(|e| e.to_string())?;
        Ok(Some(b))
    }
}

/// (путь в папке загрузчика, имя в списке): loader26.jar и lib/<имя>.
fn loader_files(m: &Manifest) -> Vec<(String, String)> {
    let mut v = vec![(LOADER_JAR.to_string(), LOADER.to_string())];
    v.extend(m.libs().into_iter().map(|l| (format!("lib/{l}"), format!("lib/{l}"))));
    v
}

/// Папка загрузчика цела: все файлы выпуска на месте и с теми же sha256.
fn loader_ok(m: &Manifest, d: &Path) -> bool {
    loader_files(m).iter().all(|(rel, name)| m.entry(name).is_some_and(|(sha, _)| sha_file(&d.join(rel)).as_deref() == Some(&sha)))
}

/// Папка, куда нас распаковал Cadance26.exe: <данные>\launcher. Мы лежим в <папка>\<хэш или b<N>>, обновление
/// кладём туда же — его ищет тот же Cadance26.exe. None — запущены не им (своя сборка).
pub fn app_dir() -> Option<PathBuf> {
    let d = std::env::current_exe().ok()?.parent()?.parent()?.to_path_buf();
    d.file_name()?.to_string_lossy().eq_ignore_ascii_case("launcher").then_some(d)
}

/// Запустились: выпуск рабочий (Cadance26.exe не сочтёт его сломанным — stub updated()). Звать в начале main.
pub fn started(build: u64) {
    if build > 0 {
        if let Some(base) = app_dir() {
            let _ = std::fs::write(base.join(format!("ok-{build}")), "");
        }
    }
}

/// Самообновление боевого лаунчера в фоне: root — папка данных. Ошибки — молча (лаунчер работает как есть).
pub fn self_update(root: &Path) -> Option<u64> {
    Upd::new(root).self_update(build(), &app_dir()?).ok().flatten()
}

#[cfg(test)]
mod tests;
