//! Лаунчер Cadance на Tauri: окно — HTML/CSS/JS из ui/, вся работа (скачивание, вход, скины, запуск игры) —
//! тот же код, что у launcher/ (подключён файлами, не копией). Настройки — общий launcher.json.
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]
#![allow(dead_code)]

#[path = "../../launcher/src/accounts.rs"]
mod accounts;
#[path = "../../launcher/src/auth.rs"]
mod auth;
#[path = "../../launcher/src/install.rs"]
mod install;
#[path = "../../launcher/src/skin.rs"]
mod skin;
#[path = "../../launcher/src/update.rs"]
mod update;

/// Номер выпуска этого Cadance (tools/publish_client.py собирает с CADANCE_BUILD = номер выпуска; своя сборка — 0).
fn build() -> u64 {
    option_env!("CADANCE_BUILD").and_then(|s| s.parse().ok()).unwrap_or(0)
}

/// Самообновление (docs/CLIENT-UPDATES.md): в подписанном списке выпуск лаунчера новее нашего — скачать его
/// (sha256 из списка) в %LOCALAPPDATA%\Cadancepp<выпуск>\ и записать app\current: Cadance.exe при следующем
/// запуске возьмёт его вместо вшитого. Ошибки — молча (лаунчер работает как есть).
fn self_update() {
    let root = Paths::new().root.clone();
    let Ok(m) = update::fetch(&root) else { return };
    let Some(b) = m.json["app"]["build"].as_u64() else { return };
    if b <= build() {
        return;
    }
    let Some(base) = std::env::var_os("LOCALAPPDATA").map(PathBuf::from) else { return };
    let base = base.join("Cadance").join("app");
    // этот выпуск уже не запустился у игрока (Cadance.exe пометил) — не берём, ждём следующий
    if std::fs::read_to_string(base.join("bad")).ok().and_then(|s| s.trim().parse::<u64>().ok()).is_some_and(|x| x >= b) {
        return;
    }
    let name = format!("b{b}");
    let dir = base.join(&name);
    let exe = dir.join("CadanceApp.exe");
    if std::fs::read_to_string(base.join("current")).ok().is_some_and(|c| c.trim() == format!("{b} {name}")) && exe.is_file() {
        return; // уже скачан
    }
    let Ok(Some(bytes)) = update::file(&root, &m, "app_win") else { return };
    if std::fs::create_dir_all(&dir).is_err() {
        return;
    }
    let tmp = dir.join("CadanceApp.exe.part");
    if std::fs::write(&tmp, &bytes).is_err() || std::fs::rename(&tmp, &exe).is_err() {
        let _ = std::fs::remove_file(&tmp);
        return;
    }
    let _ = std::fs::write(base.join("current"), format!("{b} {name}"));
}

use install::{LaunchOpts, Paths, Progress, Shared};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

/// Тот же формат, что у launcher/src/main.rs (файл launcher.json общий для обоих лаунчеров).
#[derive(Serialize, Deserialize, Clone)]
struct Config {
    nick: String,
    server: String,
    ram_mb: u32,
    #[serde(default = "d_java")]
    java: u32,
    #[serde(default = "d_gc")]
    gc: String,
    #[serde(default)]
    jfr: bool,
    #[serde(default)]
    vrd: u32,
    #[serde(default)]
    renderer: bool,
    #[serde(default)]
    key: String,
    #[serde(default)]
    key_nick: String,
    /// запомненные входы: ник строчными → ключ
    #[serde(default)]
    accounts: std::collections::BTreeMap<String, String>,
    /// поля jar-лаунчера (автонастройка и будущие) — не терять
    #[serde(flatten)]
    other: serde_json::Map<String, serde_json::Value>,
}

fn d_java() -> u32 {
    25
}
fn d_gc() -> String {
    "zgc".into()
}

const DEFAULT_SERVER: &str = "2.152.87.39:25591";

impl Default for Config {
    fn default() -> Self {
        Self { nick: String::new(), server: DEFAULT_SERVER.into(), ram_mb: 2048, java: 25, gc: d_gc(), jfr: false, vrd: 0, renderer: false, key: String::new(), key_nick: String::new(), accounts: Default::default(), other: Default::default() }
    }
}

fn config_path() -> PathBuf {
    Paths::new().root.join("launcher.json")
}

fn load_config() -> Config {
    let mut c: Config = std::fs::read(config_path()).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
    if has_key(&c) {
        c.accounts.insert(c.nick.to_lowercase(), c.key.clone()); // вошёл ещё до «запомненных»
    }
    if c.server.trim().is_empty() || c.server == "127.0.0.1:25565" || c.server == "2.152.87.39:25590" {
        c.server = DEFAULT_SERVER.into();
    }
    // server.txt рядом с exe — адрес по умолчанию для раздачи игрокам (у игроков exe — распаковщик stub/, он передаёт свой путь)
    let exe = std::env::var_os("CADANCE_EXE").map(std::path::PathBuf::from).ok_or(()).or_else(|_| std::env::current_exe().map_err(|_| ()));
    if let Ok(exe) = exe {
        if let Ok(s) = std::fs::read_to_string(exe.with_file_name("server.txt")) {
            let s = s.trim();
            if !s.is_empty() {
                c.server = s.to_string();
            }
        }
    }
    c
}

fn save_config(c: &Config) {
    let p = config_path();
    std::fs::create_dir_all(p.parent().unwrap()).ok();
    std::fs::write(p, serde_json::to_vec_pretty(c).unwrap()).ok();
}

fn valid_nick(n: &str) -> bool {
    (3..=16).contains(&n.len()) && n.chars().all(|c| c.is_ascii_alphanumeric() || c == '_')
}

fn has_key(c: &Config) -> bool {
    !c.key.is_empty() && c.key_nick.eq_ignore_ascii_case(&c.nick)
}

struct St {
    prog: Shared,
    busy: Arc<Mutex<bool>>,
    /// игра запущена, ждём входа в мир (окно продолжает спрашивать progress)
    wait: Arc<std::sync::atomic::AtomicBool>,
}

/// Всё, что окну нужно показать (ключ аккаунта в окно не отдаётся).
#[tauri::command]
fn state() -> serde_json::Value {
    let c = load_config();
    let g = Paths::new().game();
    json!({
        "nick": c.nick, "server": c.server, "ram_mb": c.ram_mb, "java": c.java, "gc": c.gc, "jfr": c.jfr, "vrd": c.vrd,
        "renderer": c.renderer, "has_key": has_key(&c), "nick_ok": valid_nick(&c.nick), "min_pass": auth::NEW_LEN, "remembered": c.accounts.keys().collect::<Vec<_>>(),
        "skin": skin::current(&g, false), "cape": skin::current(&g, true), "slim": skin::is_slim(&g),
    })
}

#[derive(Deserialize)]
struct Settable {
    nick: String,
    server: String,
    ram_mb: u32,
    java: u32,
    gc: String,
    jfr: bool,
    vrd: u32,
    renderer: bool,
}

/// Записать вход: ключ — в launcher.json (и в запомненные), ник и ключ — игре.
fn enter(mut c: Config, nick: String, key: String) {
    c.accounts.insert(nick.to_lowercase(), key.clone());
    c.key = key;
    c.key_nick = nick.clone();
    c.nick = nick;
    auth::write(&Paths::new().game(), &c.nick, &c.key);
    save_config(&c);
}

const BAD_NICK: &str = "Ник: от 3 до 16 латинских букв, цифр или _";

/// Вход: пароль сверяет общая база (docs/ACCOUNTS.md); пустой пароль — запомненный на этом компьютере.
#[tauri::command(async)]
fn login(nick: String, pass: String) -> Result<(), String> {
    let nick = nick.trim().to_string();
    if !valid_nick(&nick) {
        return Err(BAD_NICK.into());
    }
    let mut c = load_config();
    let saved = c.accounts.get(&nick.to_lowercase()).cloned().filter(|_| pass.is_empty());
    if saved.is_none() && pass.chars().count() < auth::MIN_LEN {
        return Err(if pass.is_empty() { "Введи пароль".into() } else { format!("Пароль: не короче {} символов", auth::MIN_LEN) });
    }
    let old = saved.is_some();
    let key = saved.unwrap_or_else(|| auth::key(&nick, &pass));
    match accounts::ask("login", json!({"nick": nick, "key": key})) {
        Ok(()) => {}
        Err(e) if old && e == "net" => {} // вход запомнен, а базы не слышно — пароль проверит сервер игры
        Err(e) => {
            if old && (e == "wrong" || e == "none") {
                c.accounts.remove(&nick.to_lowercase());
                save_config(&c);
                if e == "wrong" {
                    return Err("Пароль этого аккаунта сменили — введи новый.".into());
                }
            }
            return Err(accounts::text(&e));
        }
    }
    enter(c, nick, key);
    Ok(())
}

/// Регистрация: ник занимается сразу, в общей базе всех режимов.
#[tauri::command(async)]
fn register(nick: String, pass: String) -> Result<(), String> {
    let nick = nick.trim().to_string();
    if !valid_nick(&nick) {
        return Err(BAD_NICK.into());
    }
    if pass.chars().count() < auth::NEW_LEN {
        return Err(format!("Пароль: не короче {} символов", auth::NEW_LEN));
    }
    let key = auth::key(&nick, &pass);
    accounts::ask("register", json!({"nick": nick, "key": key})).map_err(|e| accounts::text(&e))?;
    enter(load_config(), nick, key);
    Ok(())
}

/// Сменить пароль своего аккаунта (профиль).
#[tauri::command(async)]
fn change_pass(old: String, pass: String) -> Result<(), String> {
    if pass.chars().count() < auth::NEW_LEN {
        return Err(format!("Новый пароль: не короче {} символов", auth::NEW_LEN));
    }
    let c = load_config();
    let (nick, key) = (c.nick.clone(), auth::key(&c.nick, &pass));
    accounts::ask("change", json!({"nick": nick, "key": auth::key(&nick, &old), "new": key}))
        .map_err(|e| if e == "wrong" { "Старый пароль неверный.".into() } else { accounts::text(&e) })?;
    enter(c, nick, key);
    Ok(())
}

/// Забыть запомненный пароль этого ника.
#[tauri::command]
fn forget(nick: String) {
    let mut c = load_config();
    c.accounts.remove(&nick.trim().to_lowercase());
    save_config(&c);
}

/// Выйти: ник и пароль остаются запомненными на экране входа; забыть — там же (forget).
#[tauri::command]
fn logout(st: tauri::State<St>) -> Result<(), String> {
    if *st.busy.lock().unwrap() {
        return Err("Идёт запуск игры — подожди".into());
    }
    let mut c = load_config();
    c.key.clear();
    c.key_nick.clear();
    auth::write(&Paths::new().game(), &c.nick, "");
    save_config(&c);
    Ok(())
}

#[tauri::command]
fn save(s: Settable) {
    let mut c = load_config();
    // ник меняется только через вход (login): ключ аккаунта привязан к нику
    let _ = &s.nick;
    c.server = s.server.trim().to_string();
    c.ram_mb = s.ram_mb.clamp(1024, 8192);
    c.java = if s.java == 8 { 8 } else { 25 };
    c.gc = if s.gc == "g1" { "g1".into() } else { "zgc".into() };
    c.jfr = s.jfr;
    c.vrd = s.vrd;
    c.renderer = s.renderer;
    save_config(&c);
}

/// «Играть»: нужен выполненный вход (login). Дальше ход — в progress().
#[tauri::command]
fn play(st: tauri::State<St>) -> Result<(), String> {
    let cfg = load_config();
    if !valid_nick(&cfg.nick) || !has_key(&cfg) {
        return Err("Сначала войди в аккаунт".into());
    }
    {
        let mut b = st.busy.lock().unwrap();
        if *b {
            return Ok(());
        }
        *b = true;
    }
    auth::write(&Paths::new().game(), &cfg.nick, &cfg.key);
    save_config(&cfg);
    let (p, busy, wait) = (st.prog.clone(), st.busy.clone(), st.wait.clone());
    std::thread::spawn(move || {
        let paths = Paths::new();
        let r = install::install(&p, &paths, cfg.java).and_then(|inst| {
            let mut c = install::command(&paths, &inst, &LaunchOpts { nick: cfg.nick, server: cfg.server, ram_mb: cfg.ram_mb, gc: cfg.gc, jfr: cfg.jfr, vrd: cfg.vrd, renderer: cfg.renderer });
            if let Ok(f) = std::fs::File::create(paths.root.join("last-game.log")) {
                if let Ok(f2) = f.try_clone() {
                    c.stdout(f).stderr(f2);
                }
            }
            let child = c.spawn().map_err(|e| format!("не запустить Java: {e}"))?;
            Ok(child)
        });
        let set = |m: String| {
            let mut g = p.lock().unwrap();
            g.status = m.clone();
            g.log.push(m);
        };
        let child = match r {
            Ok(ch) => {
                set("Игра запущена — подключаемся к серверу".to_string());
                Some(ch)
            }
            Err(e) => {
                set(format!("Ошибка: {e}"));
                None
            }
        };
        if child.is_some() {
            wait.store(true, std::sync::atomic::Ordering::SeqCst);
        }
        *busy.lock().unwrap() = false;
        if let Some(ch) = child {
            watch_join(ch, &Paths::new().root.join("last-game.log"), set);
        }
        wait.store(false, std::sync::atomic::Ordering::SeqCst);
    });
    Ok(())
}

/// Ждать входа в мир: загрузчик печатает `[mc189] JOINED` в stdout игры (он пишется в last-game.log).
/// Игра закрылась — надпись убрать (или сказать, что не успела войти): раньше она висела и без игры.
fn watch_join(mut child: std::process::Child, log: &std::path::Path, set: impl Fn(String)) {
    const MARK: &[u8] = b"[mc189] JOINED";
    let mut seen = 0usize;
    let mut joined = false;
    loop {
        // вошла — дальше ждём только её конца: журнал больше не читаем
        std::thread::sleep(std::time::Duration::from_millis(if joined { 1000 } else { 500 }));
        let closed = !matches!(child.try_wait(), Ok(None));
        if !joined {
            if let Ok(b) = std::fs::read(log) {
                let from = seen.saturating_sub(MARK.len());
                if b.len() > from && b[from..].windows(MARK.len()).any(|w| w == MARK) {
                    joined = true;
                    set("Вы подключены, приятной игры!".to_string());
                }
                seen = b.len();
            }
        }
        if closed {
            // закрылась: «приятной игры» больше не к месту
            set(if joined { String::new() } else { "Игра закрылась, не успев подключиться".to_string() });
            return;
        }
    }
}

#[tauri::command]
fn progress(st: tauri::State<St>) -> serde_json::Value {
    let g = st.prog.lock().unwrap();
    let n = g.log.len();
    json!({ "busy": *st.busy.lock().unwrap(), "wait": st.wait.load(std::sync::atomic::Ordering::SeqCst), "status": g.status, "done": g.done, "total": g.total, "log": &g.log[n.saturating_sub(40)..] })
}

/// Выбрать PNG скина или плаща (окно выбора файла).
#[tauri::command]
fn pick_skin(cape: bool) -> Result<Option<String>, String> {
    let Some(f) = rfd::FileDialog::new().add_filter("PNG", &["png"]).set_title(if cape { "Плащ (PNG 64×32)" } else { "Скин (PNG 64×64)" }).pick_file() else {
        return Ok(None);
    };
    skin::set(&Paths::new().game(), &f, cape).map(Some)
}

#[tauri::command]
fn clear_skin(cape: bool) {
    skin::clear(&Paths::new().game(), cape);
}

#[tauri::command]
fn set_slim(slim: bool) {
    skin::set_slim(&Paths::new().game(), slim);
}

/// Файлы скина и плаща игрока — для 3D-модели в окне.
#[tauri::command]
fn skin_png() -> Option<Vec<u8>> {
    std::fs::read(skin::dir(&Paths::new().game()).join("skin.png")).ok()
}

#[tauri::command]
fn cape_png() -> Option<Vec<u8>> {
    std::fs::read(skin::dir(&Paths::new().game()).join("cape.png")).ok()
}

#[tauri::command]
fn open(what: String) {
    let p = Paths::new();
    let target = match what.as_str() {
        "optifine" => p.optifine_dir(),
        "bench" => p.game().join("bench"),
        "game" => p.game(),
        // официальная страница нужной версии; файл ляжет в «Загрузки», лаунчер найдёт его сам
        "optifine_dl" => {
            let _ = std::process::Command::new("explorer").arg("https://optifine.net/adloadx?f=OptiFine_1.8.9_HD_U_M5.jar").spawn();
            return;
        }
        _ => return,
    };
    std::fs::create_dir_all(&target).ok();
    let _ = std::process::Command::new("explorer").arg(target).spawn();
}

/// Кнопки окна (рамка своя): min | max | close | drag | ismax. Возвращает «развёрнуто ли».
#[tauri::command]
fn win(window: tauri::WebviewWindow, a: String) -> bool {
    let maxed = window.is_maximized().unwrap_or(false);
    match a.as_str() {
        "min" => {
            let _ = window.minimize();
        }
        "max" => {
            let _ = if maxed { window.unmaximize() } else { window.maximize() };
            return !maxed;
        }
        "close" => {
            let _ = window.close();
        }
        "drag" => {
            let _ = window.start_dragging();
        }
        _ => {}
    }
    maxed
}

/// `Cadance --prepare-only [--java 8|25] [--verify]` — без окна, как у launcher/: всё скачать и напечатать команду
/// запуска; с `--verify` ещё и прогнать классы игры через загрузчик модов (окно игры не открывается).
fn prepare_only(argv: &[String]) -> ! {
    let java_major = argv.iter().position(|a| a == "--java").and_then(|i| argv.get(i + 1)).and_then(|v| v.parse().ok()).unwrap_or(25);
    let p: Shared = Arc::new(Mutex::new(Progress::default()));
    let paths = Paths::new();
    let pp = p.clone();
    let printer = std::thread::spawn(move || {
        let mut seen = 0;
        loop {
            std::thread::sleep(std::time::Duration::from_millis(500));
            let g = pp.lock().unwrap();
            for l in &g.log[seen..] {
                println!("{l}");
            }
            seen = g.log.len();
            if g.status == "__end" {
                break;
            }
        }
    });
    let r = install::install(&p, &paths, java_major);
    std::thread::sleep(std::time::Duration::from_millis(600));
    p.lock().unwrap().status = "__end".into();
    let _ = printer.join();
    match r {
        Ok(inst) => {
            let cfg = load_config();
            let nick = if valid_nick(&cfg.nick) { cfg.nick.clone() } else { "Player".into() };
            let c = install::command(&paths, &inst, &LaunchOpts { nick, server: cfg.server, ram_mb: cfg.ram_mb, gc: cfg.gc.clone(), jfr: cfg.jfr, vrd: cfg.vrd, renderer: cfg.renderer });
            println!("OptiFine: {}", inst.optifine.as_ref().map(|p| p.display().to_string()).unwrap_or("нет".into()));
            println!("{:?}", c);
            if argv.iter().any(|a| a == "--verify") {
                // java.exe вместо javaw, чтобы видеть вывод; игра не стартует
                let mut v = std::process::Command::new(inst.java.with_file_name("java.exe"));
                v.args(c.get_args()).arg("--mc189-verify");
                if let Some(d) = c.get_current_dir() {
                    v.current_dir(d);
                }
                let st = v.status().expect("java");
                std::process::exit(st.code().unwrap_or(1));
            }
            std::process::exit(0)
        }
        Err(e) => {
            eprintln!("ОШИБКА: {e}");
            std::process::exit(1)
        }
    }
}

/// OptiFine, вшитый при сборке (build.rs); пусто — сборка без него.
static OPTIFINE_JAR: &[u8] = include_bytes!(concat!(env!("OUT_DIR"), "/optifine.jar"));

fn main() {
    if !OPTIFINE_JAR.is_empty() {
        let _ = install::BUNDLED_OPTIFINE.set(OPTIFINE_JAR);
    }
    // запустились: выпуск рабочий (Cadance.exe не сочтёт его сломанным — stub updated())
    if build() > 0 {
        if let Some(base) = std::env::var_os("LOCALAPPDATA").map(PathBuf::from) {
            let _ = std::fs::write(base.join("Cadance").join("app").join(format!("ok-{}", build())), "");
        }
    }
    let argv: Vec<String> = std::env::args().collect();
    if argv.iter().any(|a| a == "--prepare-only") {
        prepare_only(&argv);
    }
    // проверка самообновления без окна (tools/publish_client.py, docs/CLIENT-UPDATES.md)
    if argv.iter().any(|a| a == "--self-update-only") {
        self_update();
        std::process::exit(0);
    }
    std::thread::spawn(self_update);
    tauri::Builder::default()
        .manage(St { prog: Arc::new(Mutex::new(Progress::default())), busy: Arc::new(Mutex::new(false)), wait: Default::default() })
        .invoke_handler(tauri::generate_handler![state, login, register, change_pass, forget, logout, save, play, progress, pick_skin, clear_skin, set_slim, skin_png, cape_png, open, win])
        .run(tauri::generate_context!())
        .expect("окно лаунчера");
}

#[cfg(test)]
mod tests {

    /// Регистрация, вход, запоминание, смена — на живой базе: CADANCE_ACCOUNTS=http://127.0.0.1:25690/account/ и пустая
    /// LOCALAPPDATA; cargo test -- --ignored accounts_flow (docs/ACCOUNTS.md)
    #[test]
    #[ignore]
    fn accounts_flow() {
        let nick = format!("Exe{}", std::process::id() % 1_000_000);
        let (n, p) = (|| nick.clone(), |s: &str| s.to_string());
        assert!(super::login(n(), p("secret1")).unwrap_err().contains("Такого аккаунта нет"));
        super::register(n(), p("secret1")).unwrap();
        assert!(super::register(n().to_lowercase(), p("secret2")).unwrap_err().contains("занят"));
        assert!(super::has_key(&super::load_config()));
        super::login(n(), p("")).unwrap(); // запомнен
        assert!(super::login(n(), p("чужой-пароль")).unwrap_err().contains("Неверный"));
        assert!(super::change_pass(p("не тот"), p("secret3")).unwrap_err().contains("Старый"));
        super::change_pass(p("secret1"), p("secret3")).unwrap();
        assert!(super::login(n(), p("secret1")).is_err());
        super::login(n(), p("secret3")).unwrap();
        // поля jar-лаунчера не теряются
        let mut c = super::load_config();
        c.other.insert("auto".into(), serde_json::json!(false));
        super::save_config(&c);
        super::login(n(), p("")).unwrap();
        assert_eq!(super::load_config().other["auto"], serde_json::json!(false));
    }
    use super::watch_join;
    use std::sync::{Arc, Mutex};

    fn run(write_mark: bool) -> Vec<String> {
        let dir = std::env::temp_dir().join(format!("cadance-join-{}-{write_mark}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let log = dir.join("last-game.log");
        std::fs::write(&log, b"[OptiFine] start\n").unwrap();
        // дочерний процесс живёт ~3 с; отметку дописываем через 1 с
        let child = std::process::Command::new("cmd").args(["/C", "ping -n 4 127.0.0.1 >NUL"]).spawn().unwrap();
        if write_mark {
            let l = log.clone();
            std::thread::spawn(move || {
                std::thread::sleep(std::time::Duration::from_millis(1000));
                let mut b = std::fs::read(&l).unwrap();
                b.extend_from_slice(b"[tall] ...\n[mc189] JOINED\n");
                std::fs::write(&l, b).unwrap();
            });
        }
        let got = Arc::new(Mutex::new(Vec::new()));
        let g = got.clone();
        watch_join(child, &log, move |m| g.lock().unwrap().push(m));
        let v = got.lock().unwrap().clone();
        v
    }

    #[test]
    fn joined_and_closed() {
        assert_eq!(run(true), vec!["Вы подключены, приятной игры!".to_string(), String::new()]);
        assert_eq!(run(false), vec!["Игра закрылась, не успев подключиться".to_string()]);
    }
}
