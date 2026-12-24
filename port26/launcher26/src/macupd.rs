//! Самообновление приложения Mac (Cadance26.app; README port26/mac-app «Самообновление»).
//!
//! В подписанном списке выпусков upd26 (manifest.json + manifest.sig, ключ upd26::PUBKEY — как у app_win26) запись
//! `"app_mac": {"build": N, "sha256": "…", "size": байт, "url": "https://mc-ru.org/Cadance26.dmg"}`. Сам .dmg лежит
//! на хостах выпусков как `files/<sha256>` (качаем оттуда — сайт, зеркала, запасной), `url` — запасной адрес и
//! страница «скачать вручную».
//!
//! Ход: `download` — в `<данные>/upd26/mac/Cadance26-<N>.dmg` кусками с ходом загрузки, sha256 и размер сверяются на
//! лету, до проверки файл лежит как `.part` и не считается скачанным; `staged.json` — что скачано. `apply_cmd` —
//! кладёт помощника `apply.sh` (port26/mac-app/update.sh, вшит сюда) и даёт команду: окно закрывается, помощник
//! подключает .dmg, меняет приложение на месте и открывает его снова. Итог помощник пишет в `result`
//! («ok N» | «fail N причина»), `last` читает его один раз (окно покажет причину отказа).
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;

/// Имя записи в списке выпусков.
pub const APP_MAC: &str = "app_mac";
/// Страница «скачать вручную», если в записи нет своего адреса.
pub const PAGE: &str = "https://mc-ru.org/Cadance26.dmg";
/// Больше не качаем (подписанный список — наш, но размер на хосте мог вырасти).
pub const MAX_DMG: u64 = 512 << 20;
/// Помощник замены приложения (исходник — port26/mac-app/update.sh).
pub const SCRIPT: &str = include_str!("../../mac-app/update.sh");

/// Выпуск приложения Mac из подписанного списка.
#[derive(Clone, Debug, PartialEq)]
pub struct MacApp {
    pub build: u64,
    pub sha256: String,
    pub size: u64,
    pub url: String,
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

fn is_sha(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|c| c.is_ascii_hexdigit())
}

impl MacApp {
    /// Запись "app_mac" из списка: номер > 0, sha256 (64 hex), размер 1…MAX_DMG, адрес — только https без пробелов.
    pub fn from_list(list: &Value) -> Option<Self> {
        Self::from_entry(&list[APP_MAC])
    }

    fn from_entry(a: &Value) -> Option<Self> {
        let build = a["build"].as_u64().filter(|b| *b > 0)?;
        let sha256 = a["sha256"].as_str()?.to_ascii_lowercase();
        if !is_sha(&sha256) {
            return None;
        }
        let size = a["size"].as_u64().filter(|s| *s > 0 && *s <= MAX_DMG)?;
        let url = match a["url"].as_str() {
            None => PAGE.to_string(),
            Some(u) if u.starts_with("https://") && u.len() <= 400 && !u.chars().any(|c| c.is_whitespace() || c.is_control()) => {
                u.to_string()
            }
            Some(_) => return None,
        };
        Some(Self { build, sha256, size, url })
    }

    pub fn json(&self) -> Value {
        json!({"build": self.build, "url": self.url, "sha256": self.sha256, "size": self.size})
    }
}

/// Итог прошлой замены (файл `result` помощника).
#[derive(Clone, Debug, PartialEq)]
pub struct Last {
    pub ok: bool,
    pub build: u64,
    pub why: String,
}

impl Last {
    pub fn parse(s: &str) -> Option<Self> {
        let s = s.trim();
        let (ok, rest) = if let Some(r) = s.strip_prefix("ok ") {
            (true, r)
        } else {
            (false, s.strip_prefix("fail ")?)
        };
        let (b, why) = rest.split_once(' ').unwrap_or((rest, ""));
        Some(Self { ok, build: b.trim().parse().ok()?, why: why.trim().to_string() })
    }

    pub fn json(&self) -> Value {
        json!({"ok": self.ok, "build": self.build, "why": self.why})
    }
}

/// Папка самообновления: `<данные>/upd26/mac`.
#[derive(Clone, Debug)]
pub struct Stage {
    dir: PathBuf,
}

impl Stage {
    pub fn new(root: &Path) -> Self {
        Self { dir: root.join("upd26").join("mac") }
    }

    pub fn dir(&self) -> &Path {
        &self.dir
    }

    pub fn dmg(&self, build: u64) -> PathBuf {
        self.dir.join(format!("Cadance26-{build}.dmg"))
    }

    /// Файл выпуска на диске и цел (размер и sha256 — заново, файл мог измениться).
    pub fn ready(&self, app: &MacApp) -> bool {
        let p = self.dmg(app.build);
        std::fs::metadata(&p).is_ok_and(|m| m.len() == app.size) && sha_file(&p).as_deref() == Some(app.sha256.as_str())
    }

    /// Скачанный и записанный выпуск (staged.json) — если файл ещё цел.
    pub fn staged(&self) -> Option<MacApp> {
        let v: Value = serde_json::from_slice(&std::fs::read(self.dir.join("staged.json")).ok()?).ok()?;
        let a = MacApp::from_entry(&v)?;
        self.ready(&a).then_some(a)
    }

    /// Скачать выпуск (если ещё не скачан): адреса по очереди, ход — progress(сделано, всего) не чаще чем раз в ~1%.
    /// Файл не принят, пока размер и sha256 не сошлись с подписанным списком.
    pub fn download(&self, app: &MacApp, urls: &[String], progress: &mut dyn FnMut(u64, u64)) -> Result<PathBuf, String> {
        let dmg = self.dmg(app.build);
        std::fs::create_dir_all(&self.dir).map_err(|e| format!("{}: {e}", self.dir.display()))?;
        if !self.ready(app) {
            let mut why = Vec::new();
            for u in urls {
                match self.fetch(app, u, progress) {
                    Ok(()) => {
                        why.clear();
                        break;
                    }
                    Err(e) => why.push(e),
                }
            }
            if !why.is_empty() || !self.ready(app) {
                return Err(if why.is_empty() { "некуда идти за новым лаунчером".into() } else { why.join("; ") });
            }
        }
        progress(app.size, app.size);
        std::fs::write(self.dir.join("staged.json"), app.json().to_string()).map_err(|e| e.to_string())?;
        // прежние скачанные выпуски — вон
        if let Ok(rd) = std::fs::read_dir(&self.dir) {
            for e in rd.flatten() {
                let n = e.file_name().to_string_lossy().to_string();
                if n.starts_with("Cadance26-") && e.path() != dmg {
                    let _ = std::fs::remove_file(e.path());
                }
            }
        }
        Ok(dmg)
    }

    fn fetch(&self, app: &MacApp, url: &str, progress: &mut dyn FnMut(u64, u64)) -> Result<(), String> {
        let r = crate::install::agent()
            .get(url)
            .timeout(Duration::from_secs(600))
            .call()
            .map_err(|e| format!("{url}: {e}"))?;
        if let Some(n) = r.header("Content-Length").and_then(|s| s.trim().parse::<u64>().ok()) {
            if n != app.size {
                return Err(format!("{url}: размер {n}, а в списке {}", app.size));
            }
        }
        let part = self.dir.join(format!("Cadance26-{}.dmg.part", app.build));
        let res = (|| {
            let mut f = std::fs::File::create(&part).map_err(|e| format!("{}: {e}", part.display()))?;
            let mut rd = r.into_reader().take(app.size + 1);
            let mut h = Sha256::new();
            let (mut done, mut told) = (0u64, 0u64);
            let step = (app.size / 100).max(64 << 10);
            let mut buf = vec![0u8; 64 << 10];
            loop {
                let n = rd.read(&mut buf).map_err(|e| format!("{url}: {e}"))?;
                if n == 0 {
                    break;
                }
                done += n as u64;
                if done > app.size {
                    return Err(format!("{url}: файл больше, чем в списке ({} байт)", app.size));
                }
                h.update(&buf[..n]);
                f.write_all(&buf[..n]).map_err(|e| format!("{}: {e}", part.display()))?;
                if done - told >= step {
                    told = done;
                    progress(done, app.size);
                }
            }
            f.sync_all().ok();
            if done != app.size {
                return Err(format!("{url}: оборвалось на {done} из {} байт", app.size));
            }
            if hex(&h.finalize()) != app.sha256 {
                return Err(format!("{url}: sha256 не сошёлся — не беру"));
            }
            drop(f);
            std::fs::rename(&part, self.dmg(app.build)).map_err(|e| e.to_string())
        })();
        if res.is_err() {
            let _ = std::fs::remove_file(&part);
        }
        res
    }

    /// Итог прошлой замены — один раз (файл переименовывается в result.seen).
    pub fn last(&self) -> Option<Last> {
        let p = self.dir.join("result");
        let l = Last::parse(&std::fs::read_to_string(&p).ok()?);
        let _ = std::fs::rename(&p, self.dir.join("result.seen"));
        l
    }

    /// Положить помощника и дать команду замены приложения app (путь к .app) выпуском из staged.json.
    /// pid — этот процесс (помощник ждёт, пока он закроется). Ответ — argv для /bin/sh.
    pub fn apply_cmd(&self, app_path: &str, pid: u32) -> Result<(MacApp, Vec<String>), String> {
        check_app_path(app_path)?;
        let a = self.staged().ok_or("новый лаунчер ещё не скачан (или файл испорчен) — скачай заново")?;
        let script = self.dir.join("apply.sh");
        std::fs::write(&script, SCRIPT).map_err(|e| format!("{}: {e}", script.display()))?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(&script, std::fs::Permissions::from_mode(0o700));
        }
        let _ = std::fs::remove_file(self.dir.join("result"));
        let s = |p: &Path| p.to_string_lossy().into_owned();
        let argv = vec![
            s(&script),
            pid.to_string(),
            s(&self.dmg(a.build)),
            app_path.trim_end_matches('/').to_string(),
            a.sha256.clone(),
            a.build.to_string(),
            s(&self.dir),
        ];
        Ok((a, argv))
    }
}

fn sha_file(p: &Path) -> Option<String> {
    let mut f = std::fs::File::open(p).ok()?;
    let mut h = Sha256::new();
    let mut buf = vec![0u8; 256 << 10];
    loop {
        let n = f.read(&mut buf).ok()?;
        if n == 0 {
            break;
        }
        h.update(&buf[..n]);
    }
    Some(hex(&h.finalize()))
}

/// Где лежит приложение — там его и меняем. Нельзя: не .app, не полный путь, запущено прямо из .dmg (/Volumes) или
/// macOS запустила его из «карантинной» копии (App Translocation — приложение не перенесли в «Программы»), нет прав
/// писать в папку (приложение у другого пользователя / в /Applications без прав администратора).
pub fn check_app_path(p: &str) -> Result<(), String> {
    let t = p.trim_end_matches('/');
    if !t.starts_with('/') || !t.ends_with(".app") || t.contains("/../") || t.contains('\n') {
        return Err(format!("не тот путь к приложению: {p}"));
    }
    if t.starts_with("/Volumes/") {
        return Err("Cadance запущен прямо из .dmg — перетащи его в «Программы» и открой оттуда".into());
    }
    if t.contains("/AppTranslocation/") {
        return Err("macOS запустила Cadance из временной копии — перетащи его в «Программы» и открой оттуда".into());
    }
    let path = Path::new(t);
    if !path.is_dir() {
        return Err(format!("нет приложения {t}"));
    }
    let parent = path.parent().ok_or("нет папки приложения")?;
    let probe = parent.join(format!(".cadance-upd-probe-{}", std::process::id()));
    match std::fs::write(&probe, b"") {
        Ok(()) => {
            let _ = std::fs::remove_file(&probe);
            Ok(())
        }
        Err(_) => Err(format!("нет прав менять приложения в {} — скачай Cadance26.dmg и замени вручную", parent.display())),
    }
}

/// Запустить помощника отдельной группой процессов (окно закроется — он живёт), вывод — в apply.log.
#[cfg(unix)]
pub fn spawn(argv: &[String], dir: &Path) -> Result<u32, String> {
    use std::os::unix::process::CommandExt;
    let log = std::fs::OpenOptions::new().create(true).append(true).open(dir.join("apply.log")).map_err(|e| e.to_string())?;
    let log2 = log.try_clone().map_err(|e| e.to_string())?;
    let c = std::process::Command::new("/bin/sh")
        .args(argv)
        .stdin(std::process::Stdio::null())
        .stdout(log)
        .stderr(log2)
        .process_group(0)
        .spawn()
        .map_err(|e| format!("помощник обновления не запустился: {e}"))?;
    Ok(c.id())
}

#[cfg(not(unix))]
pub fn spawn(_argv: &[String], _dir: &Path) -> Result<u32, String> {
    Err("самообновление приложения — только на macOS".into())
}

#[cfg(test)]
mod tests;
