//! AOT-кэш классов Java 25 (Project Leyden, JEP 483/514): классы Java и библиотек игры заранее разобраны и проверены —
//! загрузка игры быстрее. По умолчанию ВЫКЛЮЧЕН: включает игрок («Дополнительно» → «Кэш классов Java»).
//!
//! Как устроено (вторая версия; первая, f2a6080, отклонена на проверке — ниже, что исправлено):
//! - кэш один на (Java, файлы -cp, загрузчик): ключ — md5 их путей, размеров, времени и содержимого загрузчика;
//! - только G1 и только client.jar без подписи (быстрый запуск): классы подписанного jar Java в кэш не кладёт;
//! - строится фоном после нормального закрытия игры и ТОЛЬКО при включённой настройке (раньше настройку не смотрел):
//!   тренировка — та же команда Java, но вместо игры класс проверки загрузчика ClientBootCheck (без окна), потом сборка
//!   и проверка с `-XX:AOTMode=on`. Папка тренировки — system/aot (журналы игры не трогаются). Тренировка в самой игре
//!   не годится: в режиме record Java в ~5 раз медленнее;
//! - попыток на ключ не больше MAX_TRIES (раньше неудача повторялась после каждой игры); оборванная тоже считается;
//! - пути ключей AOT для Java — только относительные ASCII (от папки игры / папки кэша). Но если в настоящем пути к jar
//!   игры есть русские буквы (C:\Users\Иван\…), Java 25 классы из них в кэш не кладёт (проверено: «Unsupported
//!   location», относительный -cp не помогает) — тогда кэш не строится и не берётся, в настройках «недоступен»
//!   (раньше в таком пути тренировка шла впустую после каждой игры);
//! - тренировка — в объекте задания Windows «убить при закрытии»: лаунчер закрылся или упал — Java тренировки тоже
//!   (раньше оставалась сиротой); новая игра или выключение настройки — тренировка прерывается (stop);
//! - замок тренировки — открытый без общего доступа файл: умер процесс — замок свободен (без «старше часа»);
//! - сбой игры с кэшем больше не клеймит кэш сразу (раньше любой сбой, даже не из-за кэша, давал .bad): ставится
//!   .strike, следующая игра идёт БЕЗ кэша — упала и она, значит кэш ни при чём (отметка снимается); без кэша прошла —
//!   кэш виноват (.bad). Java сама сказала, что кэш не подошёл, — .bad сразу;
//! - `-XX:-AOTClassLinking` обязательно: со связыванием классы из кэша грузятся до агента и правки загрузчика молча
//!   теряются. Без него каждый класс из кэша проходит через преобразователи агента; правленые классы Java сама в кэш не
//!   кладёт («Skipping …: From ClassFileLoadHook») и подклассы их — тоже;
//! - кэш не подошёл (другие jar, битый файл) — Java (режим auto) запускается без него, игра не ждёт и не падает.
use crate::install::{no_window, Paths, FOREIGN_ENV};
use std::path::{Component, Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant, UNIX_EPOCH};

/// Главный класс тренировки (loader26): без окна, Bootstrap и все классы client.jar через правки.
pub const TRAIN_MAIN: &str = "honoka.loader26.ClientBootCheck";
const GAME_MAIN: &str = "net.minecraft.client.main.Main";
/// Меняется вместе с ключами сборки — старые кэши не подходят.
const FORMAT: &str = "aot2 -XX:-AOTClassLinking";
/// Меньше — не кэш (настоящий ~100 МБ).
const MIN_LEN: u64 = 1 << 20;
/// Тренировка дольше — бросить (обычно 3–6 мин фоном).
const TRAIN_MAX: Duration = Duration::from_secs(40 * 60);
/// Попыток построить кэш на один ключ (оборванные тоже считаются).
pub const MAX_TRIES: u32 = 3;
/// Строки журнала игры: Java сама не взяла кэш.
const REJECTED: [&str; 3] = ["error has occurred while processing the AOT cache", "Unable to use AOT cache", "Unable to map shared spaces"];

/// Аварийное выключение для всех: CADANCE26_AOT=0.
pub fn env_on() -> bool {
    std::env::var("CADANCE26_AOT").as_deref() != Ok("0")
}

pub fn dir(paths: &Paths) -> PathBuf {
    paths.sys().join("aot")
}

/// Ключ кэша: Java (файл и release), все файлы -cp, загрузчик (ещё и содержимое). None — какого-то файла нет.
pub fn key(java: &Path, cp: &[PathBuf], agent: &Path) -> Option<String> {
    let mut h = md5::Context::new();
    h.consume(FORMAT);
    stamp(&mut h, java)?;
    if let Some(home) = java.parent().and_then(Path::parent) {
        if let Ok(r) = std::fs::read(home.join("release")) {
            h.consume(&r);
        }
        let _ = stamp(&mut h, &home.join("bin").join("server").join("jvm.dll"));
    }
    for p in cp {
        stamp(&mut h, p)?;
    }
    if !cp_ascii(cp) {
        return None;
    }
    stamp(&mut h, agent)?;
    h.consume(std::fs::read(agent).ok()?);
    // библиотеки загрузчика (Class-Path: lib/asm-*.jar)
    if let Some(lib) = agent.parent().map(|d| d.join("lib")) {
        let mut l: Vec<PathBuf> = std::fs::read_dir(lib).into_iter().flatten().flatten().map(|e| e.path()).collect();
        l.sort();
        for f in l {
            stamp(&mut h, &f)?;
        }
    }
    Some(format!("{:x}", h.compute()))
}

/// Настоящие (канонические) пути -cp только ASCII. Java 25 не кладёт в кэш классы из jar, в пути к которым есть
/// русские буквы («Skipping …: Unsupported location», проверено: 5344 класса игры мимо кэша, а через ссылку-junction
/// на ASCII-путь — те же jar в кэше), как бы ни был записан -cp (относительный путь не помогает — Java его раскрывает).
/// Такой кэш почти пустой — не строить и не брать.
pub fn cp_ascii(cp: &[PathBuf]) -> bool {
    cp.iter().all(|p| std::fs::canonicalize(p).is_ok_and(|c| c.to_str().is_some_and(str::is_ascii)))
}

fn stamp(h: &mut md5::Context, p: &Path) -> Option<()> {
    let m = std::fs::metadata(p).ok().filter(|m| m.is_file())?;
    let t = m.modified().ok()?.duration_since(UNIX_EPOCH).ok()?.as_nanos();
    h.consume(p.to_string_lossy().as_bytes());
    h.consume([0u8]);
    h.consume(m.len().to_le_bytes());
    h.consume(t.to_le_bytes());
    Some(())
}

/// Путь без «.» и «..» (без обращения к диску).
fn norm(p: &Path) -> PathBuf {
    let mut r = PathBuf::new();
    for c in p.components() {
        match c {
            Component::CurDir => {}
            Component::ParentDir => {
                r.pop();
            }
            c => r.push(c),
        }
    }
    r
}

/// Путь target от папки base: ASCII, без пробелов и «=», не выше 3 уровней (как путь агента в install.rs) —
/// в полном пути бывают русские буквы, с ними Java файл не находит.
fn rel(base: &Path, target: &Path) -> Option<String> {
    let (base, target) = (norm(base), norm(target));
    let mut up = 0;
    let mut b = base.as_path();
    let r = loop {
        if let Ok(r) = target.strip_prefix(b) {
            break r;
        }
        b = b.parent()?;
        up += 1;
    };
    let r = "../".repeat(up) + &r.to_str()?.replace('\\', "/");
    (up <= 3 && r.is_ascii() && !r.contains('=') && !r.contains(' ')).then_some(r)
}

fn file(paths: &Paths, key: &str, ext: &str) -> PathBuf {
    dir(paths).join(format!("{key}.{ext}"))
}

/// Ключ для запуска игры (Java, -cp, путь агента от папки игры).
pub fn key_for(paths: &Paths, java: &Path, cp: &[PathBuf], agent: &str) -> Option<String> {
    key(java, cp, &norm(&paths.game().join(agent)))
}

/// `-XX:AOTCache=…` (путь от папки игры), если кэш для ключа готов, не помечен плохим и не на проверке (.strike).
pub fn use_arg(paths: &Paths, key: &str) -> Option<String> {
    let f = file(paths, key, "aot");
    let ok = std::fs::metadata(&f).is_ok_and(|m| m.len() >= MIN_LEN)
        && !file(paths, key, "bad").exists()
        && !file(paths, key, "strike").exists();
    ok.then(|| rel(&paths.game(), &f)).flatten().map(|r| format!("-XX:AOTCache={r}"))
}

/// Что показать в настройках.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum State {
    /// выключен
    Off,
    /// кэша ещё нет — построится после закрытия игры
    Pending,
    /// строится сейчас
    Training,
    /// готов
    Ready,
    /// не вышел или виноват в сбое — до обновления игры не используется
    Failed,
    /// в пути к папке игры не латинские буквы — Java такие jar в кэш не кладёт
    NonAscii,
}

/// Метка в last.key: путь не ASCII.
const NON_ASCII: &str = "!ascii";

/// Состояние для последней команды игры (ключ запоминается при запуске — last.key).
pub fn state(paths: &Paths, enabled: bool) -> State {
    if !enabled || !env_on() {
        return State::Off;
    }
    let k = std::fs::read_to_string(dir(paths).join("last.key")).ok().map(|s| s.trim().to_string());
    if k.as_deref() == Some(NON_ASCII) {
        return State::NonAscii;
    }
    if TRAINING.load(Ordering::SeqCst) != 0 {
        return State::Training;
    }
    let Some(k) = k else { return State::Pending };
    if file(paths, &k, "bad").exists() || tries(paths, &k) >= MAX_TRIES && !file(paths, &k, "aot").exists() {
        State::Failed
    } else if file(paths, &k, "aot").exists() {
        State::Ready
    } else {
        State::Pending
    }
}

fn tries(paths: &Paths, key: &str) -> u32 {
    std::fs::read_to_string(file(paths, key, "tries")).ok().and_then(|s| s.trim().parse().ok()).unwrap_or(0)
}

/// Что запомнить о запущенной игре (до spawn).
#[derive(Clone, Debug, Default)]
pub struct Snap {
    pub java: PathBuf,
    pub args: Vec<String>,
}

impl Snap {
    pub fn of(c: &Command) -> Snap {
        Snap {
            java: PathBuf::from(c.get_program()),
            args: c.get_args().map(|a| a.to_string_lossy().into_owned()).collect(),
        }
    }

    fn value(&self, after: &str) -> Option<&str> {
        let i = self.args.iter().position(|a| a == after)?;
        self.args.get(i + 1).map(String::as_str)
    }

    fn agent(&self) -> Option<&str> {
        self.args.iter().find_map(|a| a.strip_prefix("-javaagent:"))
    }

    fn used(&self) -> bool {
        self.args.iter().any(|a| a.starts_with("-XX:AOTCache="))
    }

    fn g1(&self) -> bool {
        self.args.iter().any(|a| a == "-XX:+UseG1GC")
    }

    /// Ключ этой игры; None — не G1 (кэш не годится), путь не ASCII или чего-то нет.
    fn key(&self, paths: &Paths) -> Option<String> {
        if !self.g1() {
            return None;
        }
        let cp: Vec<PathBuf> = std::env::split_paths(self.value("-cp")?).collect();
        key_for(paths, &self.java, &cp, self.agent()?)
    }
}

/// Ключи тренировки из команды игры: свои ключи AOT (mode) — перед агентом, путь агента — от папки кэша, без кэша,
/// JFR и конфига логов окна, журнал загрузчика — в папку кэша; вместо игры (и её аргументов) — main.
/// None — не та команда или путь не выразить ASCII.
pub fn train_args(s: &Snap, paths: &Paths, mode: &[String], main: &str) -> Option<Vec<String>> {
    let (game, d) = (paths.game(), dir(paths));
    let mut out = Vec::new();
    let mut found = false;
    let mut it = s.args.iter();
    while let Some(a) = it.next() {
        if a == GAME_MAIN {
            found = true;
            break;
        }
        if a == "-cp" {
            out.push(a.clone());
            out.push(it.next()?.clone());
            continue;
        }
        if ["-XX:AOTCache=", "-XX:AOTMode=", "-XX:AOTConfiguration=", "-XX:StartFlightRecording", "-Dlog4j.configurationFile=", "-Dhoka26.log="]
            .iter()
            .any(|p| a.starts_with(p))
        {
            continue;
        }
        if let Some(ag) = a.strip_prefix("-javaagent:") {
            out.extend(mode.iter().cloned());
            out.push("-Djava.awt.headless=true".into());
            out.push("-Dhoka26.log=train-loader.log".into());
            out.push(format!("-javaagent:{}", rel(&d, &game.join(ag))?));
            continue;
        }
        out.push(a.clone());
    }
    (found && out.iter().any(|a| a.starts_with("-javaagent:"))).then(|| {
        out.push(main.to_string());
        out
    })
}

/// Запомнить ключ запущенной игры (для строки в настройках). Ошибки не важны.
pub fn note_launch(paths: &Paths, s: &Snap) {
    let k = match s.key(paths) {
        Some(k) => k,
        None if s.g1() && s.value("-cp").is_some_and(|cp| !cp_ascii(&std::env::split_paths(cp).collect::<Vec<_>>())) => NON_ASCII.into(),
        None => return,
    };
    let _ = std::fs::create_dir_all(dir(paths));
    let _ = std::fs::write(dir(paths).join("last.key"), &k);
}

/// Что сделать после закрытия игры (чистая функция — проверяется тестами).
#[derive(Debug, PartialEq, Eq)]
pub enum After {
    Nothing,
    /// игра с кэшем упала — следующая без кэша (проверка)
    Strike,
    /// игра с кэшем прошла — снять отметку проверки, если была
    Clean,
    /// кэш виноват / Java его не взяла — больше не брать
    Bad(&'static str),
    /// проверка без кэша тоже упала — кэш ни при чём, снова брать
    Acquit,
    /// построить кэш фоном
    Train,
}

/// enabled — настройка (и CADANCE26_AOT); used — игра шла с кэшем; strike — перед этой игрой стояла отметка проверки;
/// crashed — сбой игры; rejected — Java сама написала, что кэш не подошёл; have — кэш уже есть, bad — помечен,
/// tries — попыток тренировки на этот ключ.
#[allow(clippy::too_many_arguments)]
pub fn decide(enabled: bool, used: bool, strike: bool, crashed: bool, rejected: bool, have: bool, bad: bool, tries: u32) -> After {
    if used {
        return if rejected {
            After::Bad("Java не взяла кэш")
        } else if crashed {
            After::Strike
        } else {
            After::Clean
        };
    }
    if strike {
        return if crashed { After::Acquit } else { After::Bad("с кэшем сбой, без кэша — нет") };
    }
    if !enabled || crashed || have || bad || tries >= MAX_TRIES {
        return After::Nothing;
    }
    After::Train
}

/// После закрытия игры: отметки сбоя/проверки и, если включено, тренировка фоном. enabled — настройка СЕЙЧАС.
pub fn after_game(paths: &Paths, s: &Snap, crashed: bool, enabled: bool) {
    after_game_with(paths, s, crashed, enabled, TRAIN_MAIN)
}

fn after_game_with(paths: &Paths, s: &Snap, crashed: bool, enabled: bool, main: &'static str) {
    let enabled = enabled && env_on();
    let Some(k) = s.key(paths) else { return };
    let used = s.used();
    let strike = file(paths, &k, "strike");
    let log = if used { crate::trouble::last(&String::from_utf8_lossy(&std::fs::read(paths.game_log()).unwrap_or_default()), 400_000) } else { String::new() };
    let rejected = REJECTED.iter().any(|r| log.contains(r));
    let a = decide(
        enabled,
        used,
        strike.exists(),
        crashed,
        rejected,
        file(paths, &k, "aot").exists(),
        file(paths, &k, "bad").exists(),
        tries(paths, &k),
    );
    match a {
        After::Nothing => {}
        After::Strike => {
            let _ = std::fs::write(&strike, "игра с кэшем закрылась с ошибкой — следующая без кэша\n");
        }
        After::Clean | After::Acquit => {
            let _ = std::fs::remove_file(&strike);
        }
        After::Bad(why) => {
            let _ = std::fs::write(file(paths, &k, "bad"), format!("{why}\n"));
            let _ = std::fs::remove_file(&strike);
        }
        After::Train => {
            let (paths, s) = (Paths { root: paths.root.clone() }, s.clone());
            let gen = GEN.load(Ordering::SeqCst);
            std::thread::spawn(move || {
                let _ = train(&paths, &s, &k, main, &|| GEN.load(Ordering::SeqCst) != gen);
            });
        }
    }
}

/// Поколение: stop() его меняет — идущая тренировка видит и прерывается.
static GEN: AtomicU64 = AtomicU64::new(0);
/// Идёт тренировка (для строки в настройках).
static TRAINING: AtomicU64 = AtomicU64::new(0);

/// Прервать тренировку (новая игра, выключили настройку, закрытие лаунчера). Не ждёт.
pub fn stop() {
    GEN.fetch_add(1, Ordering::SeqCst);
}

/// Одна тренировка за раз (и между лаунчерами): train.lock открыт без общего доступа. Процесс умер — Windows закрыла
/// файл, замок свободен.
struct Lock(#[allow(dead_code)] std::fs::File);
impl Lock {
    fn take(d: &Path) -> Option<Lock> {
        let mut o = std::fs::OpenOptions::new();
        o.write(true).create(true).truncate(false);
        #[cfg(windows)]
        {
            use std::os::windows::fs::OpenOptionsExt;
            o.share_mode(0);
        }
        let f = o.open(d.join("train.lock")).ok()?;
        #[cfg(not(windows))]
        {
            // без Windows — замок по create_new не нужен: лаунчер один (ui single instance)
        }
        Some(Lock(f))
    }
}

/// Объект задания Windows «убить при закрытии»: процессы тренировки умирают вместе с лаунчером.
#[cfg(windows)]
mod job {
    use std::os::windows::io::AsRawHandle;
    #[repr(C)]
    #[derive(Default)]
    struct Basic {
        per_process_time: i64,
        per_job_time: i64,
        flags: u32,
        min_ws: usize,
        max_ws: usize,
        active: u32,
        affinity: usize,
        priority: u32,
        scheduling: u32,
    }
    #[repr(C)]
    #[derive(Default)]
    struct Extended {
        basic: Basic,
        io: [u64; 6],
        process_mem: usize,
        job_mem: usize,
        peak_process: usize,
        peak_job: usize,
    }
    #[link(name = "kernel32")]
    extern "system" {
        fn CreateJobObjectW(attr: *const u8, name: *const u16) -> isize;
        fn SetInformationJobObject(job: isize, class: i32, info: *const Extended, len: u32) -> i32;
        fn AssignProcessToJobObject(job: isize, process: isize) -> i32;
    }
    const KILL_ON_JOB_CLOSE: u32 = 0x2000;
    const EXTENDED_LIMIT_INFORMATION: i32 = 9;

    /// Задание одно на лаунчер; его описатель не закрывается до выхода лаунчера.
    fn job() -> Option<isize> {
        static J: std::sync::OnceLock<Option<isize>> = std::sync::OnceLock::new();
        *J.get_or_init(|| {
            // SAFETY: без атрибутов и имени; описатель живёт до конца процесса
            let j = unsafe { CreateJobObjectW(std::ptr::null(), std::ptr::null()) };
            if j == 0 {
                return None;
            }
            let info = Extended { basic: Basic { flags: KILL_ON_JOB_CLOSE, ..Default::default() }, ..Default::default() };
            // SAFETY: структура JOBOBJECT_EXTENDED_LIMIT_INFORMATION, длина её
            let ok = unsafe { SetInformationJobObject(j, EXTENDED_LIMIT_INFORMATION, &info, std::mem::size_of::<Extended>() as u32) };
            (ok != 0).then_some(j)
        })
    }

    /// true — процесс в задании (умрёт с лаунчером).
    pub fn bind(c: &std::process::Child) -> bool {
        let Some(j) = job() else { return false };
        // SAFETY: описатель процесса жив, пока жив Child
        unsafe { AssignProcessToJobObject(j, c.as_raw_handle() as isize) != 0 }
    }

    #[test]
    fn layout() {
        assert_eq!(std::mem::size_of::<Basic>(), 64);
        assert_eq!(std::mem::size_of::<Extended>(), 144);
    }
}
#[cfg(not(windows))]
mod job {
    pub fn bind(_: &std::process::Child) -> bool {
        true
    }
}

/// Фоновый процесс Java: ниже обычного приоритета, без окна, в задании «умереть с лаунчером», вывод — в train.log.
/// Err — прервана (stop) или не уложилась.
fn run(java: &Path, d: &Path, args: &[String], log: &std::fs::File, cancelled: &dyn Fn() -> bool) -> Result<bool, String> {
    let mut c = Command::new(java);
    c.current_dir(d).args(args).stdin(Stdio::null());
    for k in FOREIGN_ENV {
        c.env_remove(k);
    }
    c.stdout(log.try_clone().map_err(|e| e.to_string())?).stderr(log.try_clone().map_err(|e| e.to_string())?);
    no_window(&mut c);
    low_priority(&mut c);
    if cancelled() {
        return Err("прервана".into());
    }
    let mut ch = c.spawn().map_err(|e| e.to_string())?;
    if !job::bind(&ch) {
        // без задания процесс может пережить лаунчер — не рисковать
        let _ = ch.kill();
        let _ = ch.wait();
        return Err("нет задания Windows для тренировки".into());
    }
    let end = Instant::now() + TRAIN_MAX;
    loop {
        if let Some(st) = ch.try_wait().map_err(|e| e.to_string())? {
            return Ok(st.success());
        }
        let why = if cancelled() {
            "прервана"
        } else if Instant::now() > end {
            "не уложилась"
        } else {
            std::thread::sleep(Duration::from_millis(250));
            continue;
        };
        let _ = ch.kill();
        let _ = ch.wait();
        return Err(why.into());
    }
}

#[cfg(windows)]
fn low_priority(c: &mut Command) {
    use std::os::windows::process::CommandExt;
    c.creation_flags(0x0800_0000 | 0x0000_4000); // CREATE_NO_WINDOW | BELOW_NORMAL_PRIORITY_CLASS
}
#[cfg(not(windows))]
fn low_priority(_: &mut Command) {}

struct Busy;
impl Busy {
    fn new() -> Busy {
        TRAINING.fetch_add(1, Ordering::SeqCst);
        Busy
    }
}
impl Drop for Busy {
    fn drop(&mut self) {
        TRAINING.fetch_sub(1, Ordering::SeqCst);
    }
}

/// Тренировка (record) → сборка (create) → проверка с AOTMode=on → <key>.aot; старые кэши удаляются.
/// Ok(true) — кэш готов; Ok(false) — не вышел или занято. main — класс тренировки (в тестах — свой);
/// cancelled — прервать (в игре: stop() после решения тренировать).
pub fn train(paths: &Paths, s: &Snap, key: &str, main: &str, cancelled: &dyn Fn() -> bool) -> Result<bool, String> {
    let d = dir(paths);
    std::fs::create_dir_all(&d).map_err(|e| e.to_string())?;
    let Some(_lock) = Lock::take(&d) else { return Ok(false) };
    let _busy = Busy::new();
    // попытка считается сразу: оборванная (лаунчер закрыли) тоже, чтобы не тренировать без конца
    let n = tries(paths, key);
    if n >= MAX_TRIES || file(paths, key, "aot").exists() || file(paths, key, "bad").exists() {
        return Ok(false);
    }
    std::fs::write(file(paths, key, "tries"), format!("{}\n", n + 1)).map_err(|e| e.to_string())?;
    let log = std::fs::File::create(d.join("train.log")).map_err(|e| e.to_string())?;
    let (conf, part, done) = (d.join("train.conf"), file(paths, key, "part"), file(paths, key, "aot"));
    let _ = std::fs::remove_file(&conf);
    let _ = std::fs::remove_file(&part);
    let flags = |m: &[&str]| -> Vec<String> {
        m.iter().map(|x| x.to_string()).chain(["-XX:-AOTClassLinking".to_string()]).collect()
    };
    let part_name = format!("{key}.part");
    let steps: [Vec<String>; 3] = [
        flags(&["-XX:AOTMode=record", "-XX:AOTConfiguration=train.conf"]),
        flags(&["-XX:AOTMode=create", "-XX:AOTConfiguration=train.conf", &format!("-XX:AOTCache={part_name}")]),
        // кэш обязан подняться (on — иначе Java не стартует) и проверка загрузчика с ним — пройти
        vec!["-XX:AOTMode=on".into(), format!("-XX:AOTCache={part_name}")],
    ];
    let mut r = Ok(true);
    for m in &steps {
        let Some(a) = train_args(s, paths, m, main) else {
            r = Ok(false);
            break;
        };
        r = run(&s.java, &d, &a, &log, cancelled);
        if r != Ok(true) {
            break;
        }
    }
    let _ = std::fs::remove_file(&conf);
    let good = r == Ok(true) && std::fs::metadata(&part).is_ok_and(|m| m.len() >= MIN_LEN);
    if !good {
        let _ = std::fs::remove_file(&part);
        if r.is_ok() {
            // честная неудача (не обрыв: Java вышла с ошибкой или кэша нет) — больше на этот ключ не пробовать
            let _ = std::fs::write(file(paths, key, "tries"), format!("{MAX_TRIES}\n"));
        }
        return r.map(|_| false);
    }
    std::fs::rename(&part, &done).map_err(|e| e.to_string())?;
    let _ = std::fs::remove_file(file(paths, key, "tries"));
    // кэши прежних ключей (другой загрузчик, Java, jar) больше не подойдут
    for f in std::fs::read_dir(&d).into_iter().flatten().flatten().map(|e| e.path()) {
        let n = f.file_name().and_then(|n| n.to_str()).unwrap_or("");
        if !n.starts_with(key) && [".aot", ".part", ".bad", ".tries", ".strike"].iter().any(|e| n.ends_with(e)) {
            let _ = std::fs::remove_file(&f);
        }
    }
    Ok(true)
}

/// Выключили настройку: прервать тренировку и убрать кэши (до ~150 МБ). Отметки .bad/.tries остаются — включат
/// снова, неудачный ключ заново не тренируется.
pub fn clear(paths: &Paths) {
    stop();
    for f in std::fs::read_dir(dir(paths)).into_iter().flatten().flatten().map(|e| e.path()) {
        let n = f.file_name().and_then(|n| n.to_str()).unwrap_or("");
        if [".aot", ".part", ".strike"].iter().any(|e| n.ends_with(e)) || n == "train.conf" {
            let _ = std::fs::remove_file(&f);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tmp(n: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("c26-aot-{n}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    fn game_snap(root: &Path, extra: &[&str]) -> Snap {
        let cp = std::env::join_paths([root.join("system/a.jar"), root.join("system/b.jar")]).unwrap();
        let mut args: Vec<String> = ["-Xmx3072M", "-XX:+UseG1GC", "-XX:+UseCompactObjectHeaders"].map(String::from).to_vec();
        args.extend(extra.iter().map(|s| s.to_string()));
        args.extend(
            [
                "-Dlog4j.configurationFile=C:/x/client.xml",
                "-Dhonoka.auto=0",
                "-javaagent:../system/loader26/loader26.jar",
                "-cp",
            ]
            .map(String::from),
        );
        args.push(cp.to_string_lossy().into_owned());
        args.extend([GAME_MAIN, "--username", "Test", "--quickPlayMultiplayer", "x:1"].map(String::from));
        Snap { java: root.join("system/runtime/j/bin/javaw.exe"), args }
    }

    fn files(root: &Path) {
        for f in ["system/a.jar", "system/b.jar", "system/loader26/loader26.jar", "system/runtime/j/bin/javaw.exe"] {
            let p = root.join(f);
            std::fs::create_dir_all(p.parent().unwrap()).unwrap();
            std::fs::write(&p, f).unwrap();
        }
        std::fs::write(root.join("system/runtime/j/release"), "JAVA_VERSION=\"25\"").unwrap();
        std::fs::create_dir_all(root.join("game/logs")).unwrap();
    }

    /// Ключ меняется от Java, jar и загрузчика (даже при том же размере); нет файла — нет ключа.
    #[test]
    fn key_tracks_files() {
        let d = tmp("key");
        files(&d);
        let paths = Paths { root: d.clone() };
        let s = game_snap(&d, &[]);
        let k0 = s.key(&paths).unwrap();
        assert_eq!(s.key(&paths).unwrap(), k0, "тот же ключ");
        assert_eq!(k0.len(), 32);
        std::fs::write(d.join("system/loader26/loader26.jar"), "system/loader26/loader26.JAR").unwrap();
        let k1 = s.key(&paths).unwrap();
        assert_ne!(k1, k0);
        std::fs::create_dir_all(d.join("system/loader26/lib")).unwrap();
        std::fs::write(d.join("system/loader26/lib/asm.jar"), "asm").unwrap();
        let k1 = s.key(&paths).unwrap();
        assert_ne!(k1, k0);
        std::thread::sleep(Duration::from_millis(20));
        std::fs::write(d.join("system/a.jar"), "другой").unwrap();
        let k2 = s.key(&paths).unwrap();
        assert_ne!(k2, k1);
        std::fs::write(d.join("system/runtime/j/release"), "JAVA_VERSION=\"26\"").unwrap();
        assert_ne!(s.key(&paths).unwrap(), k2);
        let mut z = s.clone();
        z.args.retain(|a| a != "-XX:+UseG1GC");
        z.args.push("-XX:+UseZGC".into());
        assert_eq!(z.key(&paths), None);
        std::fs::remove_file(d.join("system/b.jar")).unwrap();
        assert_eq!(s.key(&paths), None);
        std::fs::remove_dir_all(&d).unwrap();
    }

    /// Пути для Java: от папки игры/кэша, ASCII; русские буквы и пробелы ВЫШЕ общей папки не мешают.
    #[test]
    fn relative_paths() {
        let r = Path::new("C:/R");
        assert_eq!(rel(&r.join("game"), &r.join("system/aot/k.aot")).as_deref(), Some("../system/aot/k.aot"));
        assert_eq!(rel(&r.join("system/aot"), &r.join("game/../system/loader26/l.jar")).as_deref(), Some("../loader26/l.jar"));
        assert_eq!(rel(&r.join("system/aot"), &r.join("upd26/loader/ab/l.jar")).as_deref(), Some("../../upd26/loader/ab/l.jar"));
        assert_eq!(rel(&r.join("game"), &r.join("Пользователь/l.jar")), None);
        assert_eq!(rel(&r.join("game"), &r.join("a b/l.jar")), None);
        let ru = Path::new("C:/Users/Иван Петров/AppData/Local/Cadance26");
        assert_eq!(rel(&ru.join("game"), &ru.join("system/aot/k.aot")).as_deref(), Some("../system/aot/k.aot"));
        assert_eq!(rel(&ru.join("system/aot"), &ru.join("system/loader26/l.jar")).as_deref(), Some("../loader26/l.jar"));
    }

    /// Папка игрока с русскими буквами: ключа нет (ни тренировки, ни кэша), в настройках — «недоступен».
    #[test]
    fn non_ascii_root_unavailable() {
        let d = tmp("ru").join("Иван Петров");
        files(&d);
        let paths = Paths { root: d.clone() };
        let s = game_snap(&d, &[]);
        assert_eq!(s.key(&paths), None);
        after_game_with(&paths, &s, false, true, "X");
        assert!(!dir(&paths).join("train.lock").exists(), "тренировка не начиналась");
        note_launch(&paths, &s);
        assert_eq!(state(&paths, true), State::NonAscii);
        std::fs::remove_dir_all(d.parent().unwrap()).unwrap();
    }

    /// Кэш берётся только готовый, не крошечный, не помеченный плохим и не на проверке; путь — от папки игры.
    #[test]
    fn use_only_good_cache() {
        let d = tmp("use");
        let paths = Paths { root: d.clone() };
        std::fs::create_dir_all(dir(&paths)).unwrap();
        assert_eq!(use_arg(&paths, "k"), None);
        std::fs::write(file(&paths, "k", "aot"), b"small").unwrap();
        assert_eq!(use_arg(&paths, "k"), None, "огрызок");
        std::fs::write(file(&paths, "k", "aot"), vec![0u8; MIN_LEN as usize]).unwrap();
        assert_eq!(use_arg(&paths, "k").as_deref(), Some("-XX:AOTCache=../system/aot/k.aot"));
        std::fs::write(file(&paths, "k", "strike"), "x").unwrap();
        assert_eq!(use_arg(&paths, "k"), None, "на проверке");
        std::fs::remove_file(file(&paths, "k", "strike")).unwrap();
        std::fs::write(file(&paths, "k", "bad"), "x").unwrap();
        assert_eq!(use_arg(&paths, "k"), None, "помечен плохим");
        std::fs::remove_dir_all(&d).unwrap();
    }

    /// Команда тренировки: те же ключи Java и -cp, свои ключи AOT перед агентом, агент — от папки кэша, без
    /// AOTCache/JFR/конфига логов, журнал загрузчика свой, вместо игры — класс проверки без аргументов игры.
    #[test]
    fn train_command() {
        let d = tmp("train");
        let paths = Paths { root: d.clone() };
        let s = game_snap(&d, &["-XX:AOTCache=../system/aot/old.aot", "-XX:StartFlightRecording=settings=profile"]);
        let mode = vec!["-XX:AOTMode=record".to_string(), "-XX:-AOTClassLinking".into()];
        let a = train_args(&s, &paths, &mode, TRAIN_MAIN).unwrap();
        let cp = s.value("-cp").unwrap().to_string();
        assert_eq!(
            a,
            [
                "-Xmx3072M", "-XX:+UseG1GC", "-XX:+UseCompactObjectHeaders", "-Dhonoka.auto=0", "-XX:AOTMode=record",
                "-XX:-AOTClassLinking", "-Djava.awt.headless=true", "-Dhoka26.log=train-loader.log",
                "-javaagent:../loader26/loader26.jar", "-cp", &cp, TRAIN_MAIN
            ]
        );
        let mut b = s.clone();
        b.args.retain(|x| x != GAME_MAIN);
        assert_eq!(train_args(&b, &paths, &mode, TRAIN_MAIN), None);
        let mut b = s.clone();
        b.args.retain(|x| !x.starts_with("-javaagent:"));
        assert_eq!(train_args(&b, &paths, &mode, TRAIN_MAIN), None);
        let _ = std::fs::remove_dir_all(&d);
    }

    /// Решения после игры: выключено — не тренировать; сбой с кэшем — проверка без кэша; проверка решает, кто виноват;
    /// попытки кончились — не тренировать.
    #[test]
    fn decisions() {
        use After::*;
        // (enabled, used, strike, crashed, rejected, have, bad, tries)
        assert_eq!(decide(false, false, false, false, false, false, false, 0), Nothing, "настройка выключена — не тренировать");
        assert_eq!(decide(true, false, false, false, false, false, false, 0), Train);
        assert_eq!(decide(true, false, false, true, false, false, false, 0), Nothing, "после сбоя не тренировать");
        assert_eq!(decide(true, false, false, false, false, false, false, MAX_TRIES), Nothing, "попытки кончились");
        assert_eq!(decide(true, false, false, false, false, true, false, 0), Nothing, "кэш уже есть");
        assert_eq!(decide(true, false, false, false, false, false, true, 0), Nothing, "плохой ключ");
        assert_eq!(decide(true, true, false, true, false, true, false, 0), Strike, "один сбой — ещё не плохой");
        assert_eq!(decide(true, true, false, false, false, true, false, 0), Clean);
        assert!(matches!(decide(true, true, false, false, true, true, false, 0), Bad(_)), "Java не взяла");
        assert_eq!(decide(true, false, true, true, false, true, false, 0), Acquit, "без кэша тоже сбой — кэш ни при чём");
        assert!(matches!(decide(true, false, true, false, false, true, false, 0), Bad(_)), "без кэша прошло — кэш виноват");
        // выключенная настройка не мешает разобраться с отметками
        assert_eq!(decide(false, false, true, true, false, true, false, 0), Acquit);
    }

    /// Сбой с кэшем: .strike, следующая игра без кэша; та прошла — .bad; упала — отметка снимается, кэш снова берётся.
    #[test]
    fn strike_then_verdict() {
        let d = tmp("bad");
        files(&d);
        let paths = Paths { root: d.clone() };
        let with = game_snap(&d, &["-XX:AOTCache=../system/aot/x.aot"]);
        let without = game_snap(&d, &[]);
        let k = with.key(&paths).unwrap();
        assert_eq!(without.key(&paths).unwrap(), k);
        std::fs::create_dir_all(dir(&paths)).unwrap();
        std::fs::write(file(&paths, &k, "aot"), vec![0u8; MIN_LEN as usize]).unwrap();
        after_game_with(&paths, &with, false, true, "X");
        assert!(use_arg(&paths, &k).is_some(), "без сбоя — кэш остаётся");
        after_game_with(&paths, &with, true, true, "X");
        assert!(use_arg(&paths, &k).is_none() && !file(&paths, &k, "bad").exists(), "сбой — на проверку, не плохой");
        after_game_with(&paths, &without, true, true, "X");
        assert!(use_arg(&paths, &k).is_some(), "без кэша тоже упала — кэш оправдан");
        after_game_with(&paths, &with, true, true, "X");
        after_game_with(&paths, &without, false, true, "X");
        assert!(file(&paths, &k, "bad").exists() && use_arg(&paths, &k).is_none(), "без кэша прошла — кэш плохой");
        // Java сама сказала, что кэш не подошёл
        std::fs::remove_file(file(&paths, &k, "bad")).unwrap();
        std::fs::write(paths.game_log(), "[warning][aot] An error has occurred while processing the AOT cache. Run with -Xlog:aot for details.\n").unwrap();
        after_game_with(&paths, &with, false, true, "X");
        assert!(file(&paths, &k, "bad").exists());
        std::fs::remove_dir_all(&d).unwrap();
    }

    /// Неудачная тренировка не повторяется: после честной неудачи попыток больше нет; выключено — не начинается.
    #[test]
    fn failed_training_not_repeated() {
        let d = tmp("fail");
        files(&d);
        let paths = Paths { root: d.clone() };
        let s = game_snap(&d, &[]);
        let k = s.key(&paths).unwrap();
        // вместо Java — cmd: отработает без кэша, как Java, у которой сборка не вышла
        let mut s2 = s.clone();
        s2.java = PathBuf::from(std::env::var("ComSpec").unwrap_or("C:/Windows/System32/cmd.exe".into()));
        let r = train(&paths, &s2, &k, "/c exit 1", &|| false);
        assert_eq!(r, Ok(false));
        assert_eq!(tries(&paths, &k), MAX_TRIES, "после неудачи — больше не пробовать");
        assert_eq!(train(&paths, &s2, &k, "/c exit 0", &|| false), Ok(false));
        note_launch(&paths, &s);
        assert_eq!(state(&paths, true), State::Failed);
        assert_eq!(state(&paths, false), State::Off);
        assert_eq!(decide(true, false, false, false, false, false, false, tries(&paths, &k)), After::Nothing);
        // прерванная тренировка — Err, попытка посчитана, но не «все сразу»
        std::fs::remove_file(file(&paths, &k, "tries")).unwrap();
        let r = train(&paths, &s2, &k, "/c exit 0", &|| true);
        assert!(r.is_err(), "{r:?}");
        assert_eq!(tries(&paths, &k), 1);
        std::fs::remove_dir_all(&d).unwrap();
    }

    /// Замок: второй не берётся, пока первый держит; отпустили — берётся.
    #[test]
    #[cfg(windows)]
    fn lock_exclusive() {
        let d = tmp("lock");
        let a = Lock::take(&d).unwrap();
        assert!(Lock::take(&d).is_none());
        drop(a);
        assert!(Lock::take(&d).is_some());
        std::fs::remove_dir_all(&d).unwrap();
    }

    /// Процесс в задании умирает, когда закрыт последний описатель задания (как при закрытии лаунчера).
    /// Проверяется на отдельном лаунчере-посреднике нельзя — проверяем, что привязка проходит.
    #[test]
    #[cfg(windows)]
    fn job_binds() {
        let mut c = Command::new(std::env::var("ComSpec").unwrap_or("C:/Windows/System32/cmd.exe".into()));
        c.args(["/c", "ping -n 3 127.0.0.1 >nul"]).stdout(Stdio::null());
        no_window(&mut c);
        let mut ch = c.spawn().unwrap();
        assert!(job::bind(&ch));
        let _ = ch.kill();
        let _ = ch.wait();
    }

    /// Сирот нет: процесс-«лаунчер» (этот же exe тестов) запускает долгий процесс в задании и падает (kill) —
    /// долгий процесс умирает вместе с ним.
    #[test]
    #[cfg(windows)]
    fn job_kills_orphans() {
        use std::io::BufRead;
        if std::env::var_os("AOT_JOB_CHILD").is_some() {
            let mut c = Command::new(std::env::var("ComSpec").unwrap_or("C:/Windows/System32/cmd.exe".into()));
            c.args(["/c", "ping -n 60 127.0.0.1 >nul"]).stdout(Stdio::null());
            no_window(&mut c);
            let ch = c.spawn().unwrap();
            assert!(job::bind(&ch));
            println!("PID={}", ch.id());
            std::thread::sleep(Duration::from_secs(60));
            return;
        }
        let mut l = Command::new(std::env::current_exe().unwrap())
            .args(["aot::tests::job_kills_orphans", "--exact", "--nocapture", "--test-threads=1"])
            .env("AOT_JOB_CHILD", "1")
            .stdout(Stdio::piped())
            .spawn()
            .unwrap();
        let out = std::io::BufReader::new(l.stdout.take().unwrap());
        let pid = out.lines().map_while(Result::ok).find_map(|s| s.split_once("PID=").map(|(_, p)| p.trim().to_string())).unwrap();
        let alive = |pid: &str| {
            let o = Command::new("tasklist").args(["/FI", &format!("PID eq {pid}"), "/NH"]).output().unwrap();
            String::from_utf8_lossy(&o.stdout).contains(pid)
        };
        assert!(alive(&pid), "долгий процесс должен идти");
        l.kill().unwrap(); // как закрытие/падение лаунчера
        let _ = l.wait();
        let t = Instant::now();
        while alive(&pid) && t.elapsed() < Duration::from_secs(5) {
            std::thread::sleep(Duration::from_millis(100));
        }
        assert!(!alive(&pid), "процесс тренировки пережил лаунчер");
    }

    /// Настоящая Java 25 (не в обычном прогоне): AOT_JAVA=…/java.exe AOT_CP=app.jar;… AOT_AGENT=agent.jar
    /// AOT_MAIN=Класс [AOT_ROOT=папка ASCII, AOT_KEEP=1 — не удалять] cargo test -- --ignored real_jvm.
    /// Строит кэш через record/create/on.
    #[test]
    #[ignore]
    fn real_jvm() {
        let v = |k: &str| PathBuf::from(std::env::var(k).unwrap_or_else(|_| panic!("нет {k}")));
        let d = std::env::var_os("AOT_ROOT").map(PathBuf::from).unwrap_or_else(|| tmp("real"));
        let _ = std::fs::remove_dir_all(&d);
        let paths = Paths { root: d.clone() };
        std::fs::create_dir_all(paths.game()).unwrap();
        let ag = paths.sys().join("loader26/agent.jar");
        std::fs::create_dir_all(ag.parent().unwrap()).unwrap();
        std::fs::copy(v("AOT_AGENT"), &ag).unwrap();
        let lib = v("AOT_AGENT").parent().unwrap().join("lib");
        for e in std::fs::read_dir(&lib).into_iter().flatten().flatten() {
            std::fs::create_dir_all(ag.parent().unwrap().join("lib")).unwrap();
            std::fs::copy(e.path(), ag.parent().unwrap().join("lib").join(e.file_name())).unwrap();
        }
        // -cp: те же jar, но скопированные под корень
        let mut cp = Vec::new();
        for (i, f) in std::env::split_paths(&std::env::var_os("AOT_CP").unwrap()).enumerate() {
            let to = paths.sys().join("libraries").join(format!("{i}-{}", f.file_name().unwrap().to_string_lossy()));
            std::fs::create_dir_all(to.parent().unwrap()).unwrap();
            std::fs::copy(&f, &to).unwrap();
            cp.push(to);
        }
        let s = Snap {
            java: v("AOT_JAVA"),
            args: vec![
                "-XX:+UseG1GC".into(),
                "-XX:+UseCompactObjectHeaders".into(),
                "-javaagent:../system/loader26/agent.jar".into(),
                "-cp".into(),
                std::env::join_paths(&cp).unwrap().to_string_lossy().into_owned(),
                GAME_MAIN.into(),
            ],
        };
        let k = s.key(&paths).unwrap();
        let main = std::env::var("AOT_MAIN").unwrap();
        let t = Instant::now();
        assert_eq!(train(&paths, &s, &k, &main, &|| false), Ok(true), "{}", std::fs::read_to_string(dir(&paths).join("train.log")).unwrap_or_default());
        println!("тренировка {:?}", t.elapsed());
        let arg = use_arg(&paths, &k).unwrap();
        let mut c = Command::new(&s.java);
        c.current_dir(paths.game()).arg("-Xlog:class+load").arg(&arg).args(&s.args[..5]).arg(&main);
        let out = c.output().unwrap();
        let text = String::from_utf8_lossy(&out.stdout);
        assert!(out.status.success() && text.contains("source: shared objects file"), "{text}");
        println!("{arg}: {} классов из кэша", text.matches("shared objects file").count());
        if std::env::var_os("AOT_KEEP").is_none() {
            std::fs::remove_dir_all(&d).unwrap();
        }
    }
}
