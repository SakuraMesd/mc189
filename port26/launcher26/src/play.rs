//! Запуск игры без окна (как play() Cadance 1.8.9) — общий для окна egui (ui/mod.rs) и окна Mac (capi.rs): подготовка
//! (установка, загрузчик выпуска upd26), вывод игры в журнал, «подключаемся», ожидание `[mc189] JOINED`, по закрытии —
//! карточка ошибки, если это был сбой. Что окну сделать при этом (перерисоваться, убрать экран загрузки) — `Hooks`.
use crate::install::{self, Paths, Res, Shared};
use crate::remember::Session;
use crate::settings::{self, Settings};
use crate::trouble::{self, Trouble};
use crate::{home, splash};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

pub const STARTED: &str = "Игра запущена — подключаемся к серверу";
pub const JOINED: &str = "Вы подключены, приятной игры!";
/// Запуск отменили до старта Java (окно Mac, «Отмена»): без карточки ошибки.
pub const CANCELLED: &str = "Запуск отменён";
/// Ступени автонастройки (loader26 Quality.NAMES).
pub const AUTO_NAMES: [&str; 6] = ["Минимум", "Низкое", "Среднее", "Обычное", "Высокое", "Как выбрал игрок"];

/// Что окно делает, пока идёт запуск. Всё — из фоновых потоков.
pub trait Hooks: Send + Sync {
    /// состояние поменялось — перерисоваться
    fn poke(&self) {}
    /// запуск кончился или упал — убрать экран загрузки
    fn ended(&self) {}
}
impl Hooks for () {}

/// Общее с фоновыми потоками: ход установки, идёт ли подготовка (busy) или игра (wait), карточка ошибки. Поля окна
/// (U) доступны прямо через Run (Deref): `run.ctx`, `run.boot` у egui.
#[derive(Default)]
pub struct Run<U: Hooks = ()> {
    pub prog: Shared,
    pub busy: AtomicBool,
    /// игра открыта: окно не перерисовывается само, режимы не опрашиваются, герой на паузе
    pub wait: Arc<AtomicBool>,
    pub trouble: Mutex<Option<Trouble>>,
    /// сообщение самообновления — в строке состояния, пока там пусто
    pub notice: Mutex<String>,
    pub ui: U,
}

impl<U: Hooks> std::ops::Deref for Run<U> {
    type Target = U;
    fn deref(&self) -> &U {
        &self.ui
    }
}

impl<U: Hooks> Run<U> {
    pub fn poke(&self) {
        self.ui.poke();
    }
    pub fn status(&self, s: &str) {
        let mut g = self.prog.lock().unwrap();
        g.status = s.to_string();
        g.done = 0;
        g.total = 0;
        if !s.is_empty() {
            g.log.push(s.to_string());
        }
        drop(g);
        self.poke();
    }
    /// Строка об игре — только пока в ней нет своих слов (ошибка, отчёт).
    pub fn game_status(&self, s: &str) {
        let now = self.prog.lock().unwrap().status.clone();
        if now == STARTED || now == JOINED {
            self.status(s);
        }
    }
    pub fn set_trouble(&self, t: Option<Trouble>) {
        if let Some(t) = &t {
            let mut g = self.prog.lock().unwrap();
            g.log.push(format!("Ошибка: {}", t.title));
            g.status.clear();
        }
        if t.is_some() {
            self.ui.ended();
        }
        *self.trouble.lock().unwrap() = t;
        self.poke();
    }
    /// Текст строки состояния: своё или сообщение самообновления.
    pub fn status_text(&self) -> String {
        let s = self.prog.lock().unwrap().status.clone();
        if s.is_empty() {
            self.notice.lock().unwrap().clone()
        } else {
            s
        }
    }
}

/// Запуск игры: start готовит команду (установка, загрузчик выпуска), дальше — вывод игры в журнал, «подключаемся»,
/// ожидание `[mc189] JOINED`, по закрытии — карточка ошибки, если это был сбой. busy уже поднят.
pub fn launch<U: Hooks>(run: &Run<U>, paths: &Paths, start: impl FnOnce(&Shared) -> Res<(Command, Option<install::VerifyLater>)>) {
    *run.trouble.lock().unwrap() = None;
    let started = SystemTime::now() - Duration::from_secs(3);
    let r = start(&run.prog).and_then(|(mut c, verify)| {
        let (out, log) = home::game_log(paths)?;
        let err = out.try_clone().map_err(|e| e.to_string())?;
        c.stdout(out).stderr(err);
        // AOT-кэш: тренировка фоном не должна отнимать процессор и диск у запуска игры
        crate::aot::stop();
        let snap = crate::aot::Snap::of(&c);
        crate::aot::note_launch(paths, &snap);
        let child = c.spawn().map_err(|e| format!("не запустить Java: {e}"))?;
        drop(verify); // полная проверка принятого по штампу — фоном, уже после запуска игры
        Ok((child, log, snap))
    });
    match r {
        Ok((child, log, snap)) => {
            run.status(STARTED);
            run.wait.store(true, Ordering::SeqCst);
            run.busy.store(false, Ordering::SeqCst);
            run.poke();
            let (code, joined) = trouble::watch(child, &log, |s| run.game_status(&s));
            run.ui.ended();
            let t = trouble::from_game(paths, code, joined, started);
            // AOT-кэш (aot.rs): сбой с кэшем — следующая игра без него (проверка, кто виноват); кэша нет и настройка
            // включена СЕЙЧАС — построить фоном
            crate::aot::after_game(paths, &snap, t.is_some(), Settings::load(paths).aot());
            run.set_trouble(t);
            run.wait.store(false, Ordering::SeqCst);
        }
        Err(e) if e == CANCELLED => {
            install::log(&run.prog, CANCELLED);
            run.ui.ended();
            run.status(CANCELLED);
            run.busy.store(false, Ordering::SeqCst);
        }
        Err(e) => {
            install::log(&run.prog, format!("Ошибка: {e}"));
            run.status("");
            run.set_trouble(Some(trouble::from_error(&e)));
            run.busy.store(false, Ordering::SeqCst);
        }
    }
    run.poke();
}

/// «Проверить файлы»: сверить всё и скачать испорченное, игру не запускать. busy уже поднят.
pub fn repair<U: Hooks>(run: &Run<U>, paths: &Paths) {
    *run.trouble.lock().unwrap() = None;
    let loader = release_loader(&run.prog, paths);
    if let Err(e) = install::repair(&run.prog, paths, loader.as_deref()) {
        install::log(&run.prog, format!("Ошибка: {e}"));
        run.status("");
        run.set_trouble(Some(trouble::from_error(&e)));
    }
    run.busy.store(false, Ordering::SeqCst);
    run.poke();
}

/// «Собрать отчёт»: zip в game/reports (отправит игрок сам). Готов — строка состояния и путь.
pub fn report<U: Hooks>(run: &Run<U>, paths: &Paths, key: &str) -> Res<PathBuf> {
    let log = run.prog.lock().unwrap().log.clone();
    let r = crate::report::report(paths, &log, &format!("Cadance26, выпуск {}\n", upd26::build()), &[key.to_string()]);
    *run.trouble.lock().unwrap() = None;
    match &r {
        Ok(f) => run.status(&format!("Отчёт готов — пришли файл {}", f.file_name().unwrap_or_default().to_string_lossy())),
        Err(e) => run.status(&format!("Ошибка: отчёт не собрать — {e}")),
    }
    r
}

/// Загрузчик из подписанного выпуска (upd26): путь к loader26.jar; None — вшитый (нет связи и кэша, CADANCE_UPD=0
/// или свой CADANCE26_LOADER для проверок).
pub fn release_loader(p: &Shared, paths: &Paths) -> Option<PathBuf> {
    if std::env::var_os("CADANCE26_LOADER").is_some() {
        return None;
    }
    let u = upd26::Upd::new(&paths.root);
    // быстрый запуск: выпуски проверены при открытии лаунчера (prefetch) меньше FRESH назад — без сети
    let r = if Settings::load(paths).fast() { u.latest_fresh(UPD_FRESH) } else { u.latest() };
    match r {
        Ok((m, why)) => {
            if let Some(w) = why {
                install::log(p, format!("Обновления: {w}"));
            }
            match u.loader(&m) {
                Ok(Some(l)) => {
                    install::log(p, format!("Загрузчик выпуска {}", m.seq));
                    Some(l)
                }
                Ok(None) => None,
                Err(e) => {
                    install::log(p, format!("Загрузчик выпуска не скачался: {e} — беру вшитый"));
                    None
                }
            }
        }
        Err(e) => {
            install::log(p, format!("Обновления: {e} — беру вшитый загрузчик"));
            None
        }
    }
}

/// Сколько секунд проверка выпусков (upd26) считается свежей для кнопки «Играть».
pub const UPD_FRESH: u64 = 10 * 60;

/// При открытии лаунчера (фоном): проверить выпуски и заранее положить загрузчик выпуска — «Играть» потом не ждёт сети.
pub fn prefetch(root: &Path) {
    if std::env::var_os("CADANCE26_LOADER").is_some() || !upd26::on() {
        return;
    }
    let u = upd26::Upd::new(root);
    if let Ok((m, _)) = u.latest() {
        let _ = u.loader(&m);
    }
}

/// Команда игры для вошедшего: установка, адрес ИМЕНЕМ (--quickPlayMultiplayer), IP — только для HOKA26_IP.
/// То же с правкой ключей запуска (`--play` в cli.rs: пилот, свои -X, автонастройка; окно: место окна загрузки).
pub fn game_command_with(
    p: &Shared,
    paths: &Paths,
    ses: &Session,
    tweak: impl FnOnce(&mut install::LaunchOpts),
) -> Res<(Command, Option<install::VerifyLater>)> {
    let t0 = std::time::Instant::now();
    let play_ms = SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.as_millis());
    let s = Settings::load(paths);
    // выпуск загрузчика (сеть или кэш) — параллельно с проверкой файлов; нужен только в конце установки
    let got: std::sync::OnceLock<(Option<PathBuf>, u128)> = std::sync::OnceLock::new();
    let inst = std::thread::scope(|sc| {
        let h = sc.spawn(|| {
            let t = std::time::Instant::now();
            let l = release_loader(p, paths);
            (l, t.elapsed().as_millis())
        });
        let h = Mutex::new(Some(h));
        let get = || {
            got.get_or_init(|| h.lock().unwrap().take().and_then(|h| h.join().ok()).unwrap_or((None, 0))).0.clone()
        };
        let r = install::install_with(p, paths, &get);
        get();
        r
    })?;
    let upd_ms = got.get().map_or(0, |g| g.1);
    let mut o = s.launch_opts(&paths.root, &ses.nick);
    if splash::enabled(s.boot_screen) {
        // экран загрузки игры продолжает кольцо окна загрузки лаунчера с того же места (Splash.java)
        o.extra.push(format!("-Dhonoka.splashFrom={}", splash::FROM));
        if s.game_fullscreen {
            o.extra.push(install::FULLSCREEN.into());
        }
    }
    tweak(&mut o);
    let addr = settings::resolve(&o.server)?;
    let ip = match addr.ip() {
        std::net::IpAddr::V4(v) => v.to_string(),
        std::net::IpAddr::V6(v) => v.segments().iter().map(|x| format!("{x:x}")).collect::<Vec<_>>().join(":"),
    };
    let mut c = install::command(paths, &inst, &o);
    c.env("HOKA26_NAME", &ses.nick)
        .env("HOKA26_KEY", &ses.key)
        .env("HOKA26_IP", ip)
        .env("HOKA26_PORT", addr.port().to_string())
        .env("HOKA26_PLAY_MS", play_ms.to_string())
        .env(
            "HOKA26_LAUNCH",
            format!(
                "проверка выпусков {upd_ms} мс (параллельно), установка и команда {} мс ({}), быстрый запуск {}",
                t0.elapsed().as_millis(),
                inst.steps,
                if s.fast() { "вкл" } else { "выкл" }
            ),
        );
    Ok((c, Some(inst.verify)))
}

/// Ступень автонастройки, которую выбрала игра (game/.cadance-auto: level=N).
pub fn auto_level(game: &Path) -> Option<String> {
    let s = std::fs::read_to_string(game.join(".cadance-auto")).ok()?;
    let l = s.lines().find_map(|l| l.strip_prefix("level="))?.trim().parse::<usize>().ok()?;
    AUTO_NAMES.get(l).map(|s| s.to_string())
}

/// Подпись под «Автонастройка качества» (настройки).
pub fn auto_text(on: bool, level: Option<&str>) -> String {
    if !on {
        "Выключена: качество задаёшь ты в настройках игры".to_string()
    } else {
        match level {
            None => "Игра сама подберёт качество под этот компьютер".to_string(),
            Some(l) => format!("Подбирает качество под этот компьютер. Сейчас: {l}"),
        }
    }
}

/// Подпись под «Кэш классов Java» (Дополнительно).
pub fn aot_text(s: &Settings, paths: &Paths, g1: bool) -> &'static str {
    if !s.aot_cache {
        "Выключен"
    } else if !s.fast() {
        "Нужен быстрый запуск"
    } else if !g1 {
        "Работает только с G1"
    } else {
        use crate::aot::State as A;
        match crate::aot::state(paths, s.aot()) {
            A::Off => "Выключен",
            A::Pending => "Соберётся после игры",
            A::Training => "Собирается фоном…",
            A::Ready => "Готов",
            A::Failed => "Не вышел, ждём обновления",
            A::NonAscii => "Недоступен: путь не латиницей",
        }
    }
}

/// Папка в проводнике (Finder, файловом менеджере).
pub fn open(d: &Path) {
    let _ = std::fs::create_dir_all(d);
    let prog = if cfg!(windows) {
        "explorer"
    } else if cfg!(target_os = "macos") {
        "open"
    } else {
        "xdg-open"
    };
    let _ = Command::new(prog).arg(d).spawn();
}

/// Файл, выделенный в проводнике (Finder).
pub fn show_file(f: &Path) {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        // путь одной строкой и без лишних кавычек: иначе explorer не выделит файл
        let _ = Command::new("explorer").raw_arg(format!("/select,\"{}\"", f.display())).spawn();
    }
    #[cfg(target_os = "macos")]
    {
        let _ = Command::new("open").arg("-R").arg(f).spawn();
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    open(f.parent().unwrap_or(f));
}
