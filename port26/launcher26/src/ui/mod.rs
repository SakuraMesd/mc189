//! Окно Cadance26 — повтор Cadance 1.8.9 (launcher-tauri/ui: index.html, style.css, app.js; launcher-jar Ui.java) на egui:
//! окно 1180×664 без системной рамки (свои «свернуть»/«закрыть», перетаскивание за шапку), экран входа и регистрации,
//! слева Главная / Профиль / Настройки, в центре страница, справа режимы с онлайном. Раскладка — те же абсолютные
//! координаты, что у Cadance (getBoundingClientRect в Chrome при окне 1180×664). Логика — модули лаунчера (W1).
pub mod boot;
mod draw;
pub mod look;
pub mod shot;

use crate::hero::{self, Hero};
use crate::install::{self, Paths, Res, Shared};
use crate::modes::{self, Mode};
use crate::remember::{Session, Store};
use crate::settings::{self, Settings};
use crate::trouble::{self, Trouble};
use crate::{home, report, skin};
use eframe::egui;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime};

pub const STARTED: &str = "Игра запущена — подключаемся к серверу";
pub const JOINED: &str = "Вы подключены, приятной игры!";
/// Ступени автонастройки (loader26 Quality.NAMES).
const AUTO_NAMES: [&str; 6] = ["Минимум", "Низкое", "Среднее", "Обычное", "Высокое", "Как выбрал игрок"];

/// Общее с фоновыми потоками: ход установки, идёт ли подготовка (busy) или игра (wait), карточка ошибки.
#[derive(Default)]
pub struct Run {
    pub prog: Shared,
    pub busy: AtomicBool,
    /// игра открыта: окно не перерисовывается само, режимы не опрашиваются, герой на паузе
    pub wait: Arc<AtomicBool>,
    pub trouble: Mutex<Option<Trouble>>,
    /// сообщение самообновления — в строке состояния, пока там пусто
    pub notice: Mutex<String>,
    pub ctx: Mutex<Option<egui::Context>>,
    /// окно загрузки после «Играть» (boot.rs): от запуска игры до её первого кадра
    pub boot: Mutex<Option<boot::Boot>>,
}

impl Run {
    pub fn poke(&self) {
        if let Some(c) = self.ctx.lock().unwrap().as_ref() {
            c.request_repaint();
        }
    }
    fn status(&self, s: &str) {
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
    fn game_status(&self, s: &str) {
        let now = self.prog.lock().unwrap().status.clone();
        if now == STARTED || now == JOINED {
            self.status(s);
        }
    }
    fn set_trouble(&self, t: Option<Trouble>) {
        if let Some(t) = &t {
            let mut g = self.prog.lock().unwrap();
            g.log.push(format!("Ошибка: {}", t.title));
            g.status.clear();
        }
        if t.is_some() {
            *self.boot.lock().unwrap() = None;
        }
        *self.trouble.lock().unwrap() = t;
        self.poke();
    }
}

/// Запуск игры (как play() Cadance 1.8.9): start готовит команду (установка, загрузчик выпуска), дальше — вывод игры в
/// журнал, «подключаемся», ожидание `[mc189] JOINED`, по закрытии — карточка ошибки, если это был сбой. busy уже поднят.
pub fn launch(run: &Run, paths: &Paths, start: impl FnOnce(&Shared) -> Res<(Command, Option<install::VerifyLater>)>) {
    *run.trouble.lock().unwrap() = None;
    let started = SystemTime::now() - Duration::from_secs(3);
    let r = start(&run.prog).and_then(|(mut c, verify)| {
        let (out, log) = home::game_log(paths)?;
        let err = out.try_clone().map_err(|e| e.to_string())?;
        c.stdout(out).stderr(err);
        let child = c.spawn().map_err(|e| format!("не запустить Java: {e}"))?;
        drop(verify); // полная проверка принятого по штампу — фоном, уже после запуска игры
        Ok((child, log))
    });
    match r {
        Ok((child, log)) => {
            run.status(STARTED);
            run.wait.store(true, Ordering::SeqCst);
            run.busy.store(false, Ordering::SeqCst);
            run.poke();
            let (code, joined) = trouble::watch(child, &log, |s| run.game_status(&s));
            *run.boot.lock().unwrap() = None;
            run.set_trouble(trouble::from_game(paths, code, joined, started));
            run.wait.store(false, Ordering::SeqCst);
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
/// То же с правкой ключей запуска (`--play` в cli.rs: пилот, свои -X, автонастройка).
pub(crate) fn game_command_with(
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
    if boot::enabled(s.boot_screen) {
        // экран загрузки игры продолжает кольцо окна загрузки лаунчера с того же места (Splash.java)
        o.extra.push(format!("-Dhonoka.splashFrom={}", boot::FROM));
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

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Screen {
    Auth,
    Register,
    Main,
}

#[derive(Clone, Copy, PartialEq)]
enum Field {
    ANick,
    APass,
    RNick,
    ROld,
    RPass,
    RRepeat,
}

type Ask = std::thread::JoinHandle<Result<Session, String>>;

pub struct App {
    pub paths: Paths,
    game: PathBuf,
    shot: bool,
    tex: look::Tex,
    pub screen: Screen,
    pub page: &'static str,
    advanced: bool,
    pub settings: Settings,
    pub session: Option<Session>,
    a_nick: String,
    a_pass: String,
    r_nick: String,
    r_old: String,
    r_pass: String,
    r_repeat: String,
    /// пароль набранного ника запомнен — подсказка «Пароль запомнен» и «Забыть»
    a_hint: bool,
    pub a_msg: String,
    pub r_msg: String,
    prof_msg: String,
    prof_ok: bool,
    changing: bool,
    asking: Option<(bool, Ask)>,
    focus: Option<Field>,
    pub run: Arc<Run>,
    modes: Arc<Mutex<Vec<Mode>>>,
    home_hero: Hero,
    prof_hero: Hero,
    skin_name: Option<String>,
    cape_name: Option<String>,
    slim: bool,
    auto_level: Option<String>,
    /// анимации наведения/нажатия (как transition в style.css): (a, b)
    anim: HashMap<&'static str, [f32; 2]>,
    hover: HashMap<&'static str, bool>,
    down: Option<&'static str>,
    waited: bool,
    last_t: f64,
    /// лаунчер свёрнут окном загрузки — развернуть, когда игра закроется
    boot_min: bool,
    /// размер и место лаунчера до перехода — вернуть после (draw.rs)
    home_rect: Option<egui::Rect>,
    /// окно пустое до этого времени (сворачивается после перехода)
    blank_until: Option<std::time::Instant>,
}

/// Пустая строка ника: на экране входа фокус — на нике, иначе — на пароле.
fn auth_focus(nick: &str) -> Field {
    if nick.is_empty() {
        Field::ANick
    } else {
        Field::APass
    }
}

impl App {
    pub fn new(paths: Paths, shot: bool) -> Self {
        let game = paths.game();
        let settings = if shot { Settings { nick: "Player".into(), ..Default::default() } } else { Settings::load(&paths) };
        let run = Arc::new(Run::default());
        let modes = if shot { Arc::new(Mutex::new(modes::builtin())) } else { modes::poll(paths.root.clone(), run.wait.clone()) };
        let session = if shot { Some(Session { nick: "Player".into(), key: "0".into() }) } else { Store::new(&paths.root).session() };
        let mut a = Self {
            paths,
            game,
            shot,
            tex: Default::default(),
            screen: Screen::Main,
            page: "home",
            advanced: false,
            settings,
            session,
            a_nick: String::new(),
            a_pass: String::new(),
            r_nick: String::new(),
            r_old: String::new(),
            r_pass: String::new(),
            r_repeat: String::new(),
            a_hint: false,
            a_msg: String::new(),
            r_msg: String::new(),
            prof_msg: String::new(),
            prof_ok: false,
            changing: false,
            asking: None,
            focus: None,
            run,
            modes,
            home_hero: Hero::new(hero::Mode::Home),
            prof_hero: Hero::new(hero::Mode::Show),
            skin_name: None,
            cape_name: None,
            slim: false,
            auto_level: None,
            anim: HashMap::new(),
            hover: HashMap::new(),
            down: None,
            waited: false,
            boot_min: false,
            home_rect: None,
            blank_until: None,
            last_t: 0.,
        };
        if shot {
            a.auto_level = Some("Обычное".into());
            a.home_hero.freeze(0.); // снимок 1.8.9 рисует героя в момент запуска
            a.prof_hero.freeze(0.);
        } else {
            a.reload_skin();
        }
        if a.session.is_none() {
            a.show_auth();
        }
        a
    }

    /// Снимок страницы: auth | register | home | trouble | profile | settings (и advanced, remembered, change).
    pub fn shot_page(&mut self, which: &str) {
        match which {
            "auth" | "вход" | "login" => {
                self.settings.nick.clear();
                self.show_auth();
            }
            "register" | "регистрация" => {
                self.show_auth();
                self.show_registration(true);
            }
            "remembered" => {
                self.settings.nick = "Takuyamov".into();
                self.show_auth();
                self.a_hint = true;
            }
            "change" => self.show_change(),
            // окно загрузки после «Играть» (boot.rs): boot1 — начало, boot2 — середина, boot3 — у первого кадра
            "boot0" | "boot1" | "boot2" | "boot3" => {
                let t = std::time::Instant::now();
                let ago = std::time::Duration::from_millis(match which { "boot0" => 280, "boot1" => 1500, "boot2" => 5000, _ => 10400 });
                *self.run.boot.lock().unwrap() = Some(boot::Boot::new(t - ago, 10.5));
            }
            "advanced" => {
                self.page = "settings";
                self.advanced = true;
            }
            p => {
                if p.starts_with("trouble") {
                    *self.run.trouble.lock().unwrap() = trouble::find("run", if p == "trouble2" { "[nvoglv" } else { "java heap space" });
                }
                self.page = match p {
                    "profile" | "профиль" => "profile",
                    "settings" | "настройки" => "settings",
                    _ => "home",
                };
            }
        }
        // как у Cadance при открытии: в фокусе только ник пустого экрана входа
        if !matches!(which, "auth" | "вход" | "login") {
            self.focus = None;
        }
    }

    fn store(&self) -> Store {
        Store::new(&self.paths.root)
    }
    fn busy(&self) -> bool {
        self.run.busy.load(Ordering::SeqCst)
    }

    // ---------------------------------------------------------------- состояние (как Ui.java / app.js)

    fn show_auth(&mut self) {
        self.screen = Screen::Auth;
        self.a_nick = self.settings.nick.clone();
        self.a_pass.clear();
        self.a_msg.clear();
        self.nick_typed();
        self.focus = Some(auth_focus(&self.a_nick));
    }

    fn show_registration(&mut self, on: bool) {
        if self.asking.is_some() {
            return;
        }
        let back = !on && self.changing;
        self.changing = false;
        self.form(on, back);
    }

    /// Профиль → «Сменить пароль»: та же форма, вместо ника — старый пароль.
    fn show_change(&mut self) {
        self.changing = true;
        self.form(true, false);
    }

    fn form(&mut self, on: bool, to_profile: bool) {
        self.screen = if on { Screen::Register } else if to_profile { Screen::Main } else { Screen::Auth };
        for f in [&mut self.r_nick, &mut self.r_old, &mut self.r_pass, &mut self.r_repeat] {
            f.clear();
        }
        if on && !self.changing {
            self.r_nick = self.a_nick.trim().to_string(); // уже набрал ник на экране входа
        }
        self.r_msg.clear();
        if !to_profile {
            self.focus = Some(if on {
                if self.changing {
                    Field::ROld
                } else if self.r_nick.is_empty() {
                    Field::RNick
                } else {
                    Field::RPass
                }
            } else {
                Field::ANick
            });
        }
    }

    /// Ник на экране входа меняется: пароль этого ника запомнен — сказать об этом.
    fn nick_typed(&mut self) {
        let n = self.a_nick.trim();
        self.a_hint = !self.shot && !n.is_empty() && self.store().has(n);
        if self.asking.is_none() {
            self.a_msg.clear();
        }
    }

    fn forget(&mut self) {
        let _ = self.store().forget(self.a_nick.trim());
        self.nick_typed();
        self.focus = Some(Field::APass);
    }

    fn ask(&mut self, f: impl FnOnce(Store) -> Result<Session, String> + Send + 'static) {
        if self.asking.is_some() {
            return;
        }
        let st = self.store();
        let reg = self.screen == Screen::Register;
        let ctx = self.run.ctx.lock().unwrap().clone();
        self.asking = Some((
            reg,
            std::thread::spawn(move || {
                let r = f(st);
                if let Some(c) = ctx {
                    c.request_repaint();
                }
                r
            }),
        ));
    }

    /// Ответ базы пришёл.
    fn asked(&mut self) {
        if !self.asking.as_ref().is_some_and(|(_, t)| t.is_finished()) {
            return;
        }
        let (reg, t) = self.asking.take().unwrap();
        let ch = self.changing;
        match t.join().unwrap_or_else(|_| Err("Ошибка: вход не удался".into())) {
            Ok(s) => {
                self.settings.nick = s.nick.clone();
                self.session = Some(s);
                if reg && ch {
                    self.show_registration(false);
                    self.prof_ok = true;
                    self.prof_msg = "Пароль изменён.".into();
                } else {
                    self.entered();
                }
            }
            Err(e) => {
                if reg {
                    self.r_msg = e;
                } else {
                    self.nick_typed(); // запомненный пароль мог оказаться старым
                    self.a_msg = e;
                }
            }
        }
    }

    fn do_login(&mut self) {
        if self.asking.is_some() {
            return;
        }
        let pw = self.a_pass.clone();
        let nick = self.a_nick.trim().to_string();
        self.a_msg.clear();
        self.ask(move |st| st.login(&nick, &pw));
    }

    fn entered(&mut self) {
        self.a_pass.clear();
        for f in [&mut self.r_nick, &mut self.r_old, &mut self.r_pass, &mut self.r_repeat] {
            f.clear();
        }
        self.prof_msg.clear();
        self.reload_skin();
        self.page = "home";
        self.screen = Screen::Main;
    }

    fn do_logout(&mut self) {
        match self.store().logout(self.busy()) {
            Err(e) => {
                self.prof_ok = false;
                self.prof_msg = e;
            }
            Ok(()) => {
                if !self.run.wait.load(Ordering::SeqCst) {
                    self.run.prog.lock().unwrap().status.clear(); // прошлые надписи — не про следующий аккаунт
                }
                self.session = None;
                self.show_auth();
            }
        }
    }

    /// Форма регистрации и смены пароля.
    fn do_register(&mut self) {
        if self.asking.is_some() {
            return;
        }
        let first = if self.changing { self.r_old.as_str() } else { self.r_nick.trim() };
        if first.is_empty() || self.r_pass.is_empty() || self.r_repeat.is_empty() {
            self.r_msg = "Заполни все поля.".into();
        } else if self.r_pass != self.r_repeat {
            self.r_msg = crate::auth::MISMATCH.into();
            self.focus = Some(Field::RRepeat);
        } else {
            self.r_msg.clear();
            let (nick, old, pw, rep) = (self.r_nick.trim().to_string(), self.r_old.clone(), self.r_pass.clone(), self.r_repeat.clone());
            if self.changing {
                self.ask(move |st| st.change_pass(&old, &pw, &rep));
            } else {
                self.ask(move |st| st.register(&nick, &pw, &rep));
            }
        }
    }

    fn reload_skin(&mut self) {
        self.skin_name = skin::current(&self.game, false);
        self.cape_name = skin::current(&self.game, true);
        self.slim = skin::is_slim(&self.game);
        self.home_hero.load(&self.game);
        self.prof_hero.load(&self.game);
    }

    fn pick_skin(&mut self, cape: bool) {
        let Some(f) = rfd::FileDialog::new()
            .add_filter("PNG", &["png"])
            .set_title(if cape { "Плащ (PNG 64×32)" } else { "Скин (PNG 64×64)" })
            .pick_file()
        else {
            return;
        };
        match skin::set(&self.game, &f, cape) {
            Ok(_) => {
                self.prof_ok = true;
                self.prof_msg = skin::DONE.into();
            }
            Err(e) => {
                self.prof_ok = false;
                self.prof_msg = e;
            }
        }
        self.reload_skin();
    }

    fn save(&mut self) {
        if !self.shot {
            let _ = self.settings.save(&self.paths);
        }
    }

    fn mode(&self) -> Option<Mode> {
        let l = self.modes.lock().unwrap();
        l.iter().find(|m| m.id == self.settings.mode).or(l.first()).cloned()
    }

    fn play(&mut self) {
        if self.busy() {
            return;
        }
        let Some(ses) = self.session.clone() else {
            self.show_auth();
            return;
        };
        self.run.busy.store(true, Ordering::SeqCst);
        // место окна загрузки в пикселях экрана «x,y,ш,в»: окно игры встаёт туда же без рамки (loader26 Join.place)
        let mut win = None;
        if boot::enabled(self.settings.boot_screen) {
            *self.run.boot.lock().unwrap() = Some(boot::Boot::new(std::time::Instant::now(), boot::expected(&self.paths.root)));
            if !self.settings.game_fullscreen {
                if let Some(c) = self.run.ctx.lock().unwrap().clone() {
                    let (r, k) = c.input(|i| (i.viewport().outer_rect, i.viewport().native_pixels_per_point.unwrap_or(1.)));
                    win = r.map(|r| format!("{},{},{},{}", (r.min.x * k).round(), (r.min.y * k).round(), (r.width() * k).round(), (r.height() * k).round()));
                }
            }
        }
        let (run, paths) = (self.run.clone(), self.paths.clone());
        std::thread::spawn(move || {
            launch(&run, &paths, |p| {
                game_command_with(p, &paths, &ses, |o| {
                    if let Some(w) = win {
                        o.extra.push(format!("-Dhonoka.win={w}"));
                    }
                })
            })
        });
    }

    /// «Проверить файлы»: сверить всё и скачать испорченное, игру не запускать.
    fn repair(&mut self) {
        if self.busy() {
            return;
        }
        self.run.busy.store(true, Ordering::SeqCst);
        *self.run.trouble.lock().unwrap() = None;
        let (run, paths) = (self.run.clone(), self.paths.clone());
        std::thread::spawn(move || {
            let loader = release_loader(&run.prog, &paths);
            if let Err(e) = install::repair(&run.prog, &paths, loader.as_deref()) {
                install::log(&run.prog, format!("Ошибка: {e}"));
                run.status("");
                run.set_trouble(Some(trouble::from_error(&e)));
            }
            run.busy.store(false, Ordering::SeqCst);
            run.poke();
        });
    }

    /// «Собрать отчёт»: zip в game/reports, показать в проводнике — отправит игрок сам.
    fn report(&mut self) {
        let (run, paths) = (self.run.clone(), self.paths.clone());
        let key = self.session.as_ref().map(|s| s.key.clone()).unwrap_or_default();
        std::thread::spawn(move || {
            let log = run.prog.lock().unwrap().log.clone();
            let r = report::report(&paths, &log, &format!("Cadance26, выпуск {}\n", upd26::build()), &[key]);
            *run.trouble.lock().unwrap() = None;
            match r {
                Ok(f) => {
                    run.status(&format!("Отчёт готов — пришли файл {}", f.file_name().unwrap_or_default().to_string_lossy()));
                    show_file(&f);
                }
                Err(e) => run.status(&format!("Ошибка: отчёт не собрать — {e}")),
            }
        });
    }

    fn status_text(&self) -> String {
        let s = self.run.prog.lock().unwrap().status.clone();
        if s.is_empty() {
            self.run.notice.lock().unwrap().clone()
        } else {
            s
        }
    }

    fn read_auto_level(&self) -> Option<String> {
        let s = std::fs::read_to_string(self.game.join(".cadance-auto")).ok()?;
        let l = s.lines().find_map(|l| l.strip_prefix("level="))?.trim().parse::<usize>().ok()?;
        AUTO_NAMES.get(l).map(|s| s.to_string())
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

/// Файл, выделенный в проводнике.
fn show_file(f: &Path) {
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt;
        // путь одной строкой и без лишних кавычек: иначе explorer не выделит файл
        let _ = Command::new("explorer").raw_arg(format!("/select,\"{}\"", f.display())).spawn();
    }
    #[cfg(not(windows))]
    open(f.parent().unwrap_or(f));
}

/// Значок окна — логотип.
fn icon() -> Option<egui::IconData> {
    let i = image::load_from_memory(include_bytes!("../../icons/icon.png")).ok()?.to_rgba8();
    Some(egui::IconData { width: i.width(), height: i.height(), rgba: i.into_raw() })
}

/// Стиль egui под Cadance: без рамок и фона, выделение и курсор как у полей Cadance.
pub fn style(ctx: &egui::Context, blink: bool) {
    look::fonts(ctx);
    ctx.tessellation_options_mut(|o| o.feathering = false);
    ctx.style_mut(|s| {
        let v = &mut s.visuals;
        v.panel_fill = egui::Color32::TRANSPARENT;
        v.window_fill = egui::Color32::TRANSPARENT;
        v.extreme_bg_color = egui::Color32::TRANSPARENT;
        v.selection.bg_fill = look::hex(0x2f64d6);
        v.selection.stroke = egui::Stroke::new(1_f32, egui::Color32::WHITE);
        v.text_cursor.stroke = egui::Stroke::new(1_f32, look::TEXT);
        v.text_cursor.blink = blink;
        v.override_text_color = Some(look::TEXT);
        s.spacing.scroll.bar_width = 8.;
        s.spacing.scroll.floating = false;
        v.widgets.inactive.bg_fill = look::EDGE_DIM;
        v.widgets.hovered.bg_fill = look::EDGE;
        v.widgets.active.bg_fill = look::EDGE;
    });
}

/// Окно (настоящее).
pub fn window(paths: Paths) -> Res<()> {
    let mut vp = egui::ViewportBuilder::default()
        .with_title("Cadance")
        .with_inner_size([look::W, look::H])
        .with_decorations(false)
        .with_transparent(true)
        .with_resizable(false);
    if let Some(i) = icon() {
        vp = vp.with_icon(i);
    }
    let options = eframe::NativeOptions { viewport: vp, centered: true, ..Default::default() };
    eframe::run_native(
        "Cadance",
        options,
        Box::new(move |cc| {
            style(&cc.egui_ctx, true);
            let app = App::new(paths, false);
            *app.run.ctx.lock().unwrap() = Some(cc.egui_ctx.clone());
            // самообновление лаунчера — фоном (Cadance26.exe возьмёт его при следующем запуске)
            let (run, root) = (app.run.clone(), app.paths.root.clone());
            std::thread::spawn(move || {
                // сначала выпуски и загрузчик для «Играть» (FAST-START26), потом самообновление
                if Settings::load(&Paths { root: root.clone() }).fast() {
                    prefetch(&root);
                }
                if let Some(n) = upd26::self_update(&root) {
                    *run.notice.lock().unwrap() = format!("Лаунчер обновлён до выпуска {n} (со след. запуска)");
                    run.poke();
                }
            });
            Ok(Box::new(app))
        }),
    )
    .map_err(|e| e.to_string())
}

/// Снимок страницы в PNG без показа окна.
pub fn shot_png(out: &Path, which: &str) -> Res<()> {
    let ctx = egui::Context::default();
    style(&ctx, false);
    let root = std::env::temp_dir().join(format!("cadance26-shot-{}", std::process::id()));
    let mut app = App::new(Paths { root: root.clone() }, true);
    app.shot_page(which);
    let img = shot::render(&ctx, 4, |c| app.frame(c));
    let _ = std::fs::remove_dir_all(&root);
    img.save(out).map_err(|e| format!("{}: {e}", out.display()))
}

impl eframe::App for App {
    fn clear_color(&self, _: &egui::Visuals) -> [f32; 4] {
        [0.; 4] // окно прозрачное за ступенчатой рамкой
    }
    fn update(&mut self, ctx: &egui::Context, _: &mut eframe::Frame) {
        self.frame(ctx);
    }
}

#[cfg(test)]
mod tests;
