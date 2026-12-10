//! Лаунчер Minecraft 1.8.9 + OptiFine: скачивает всё сам и сразу подключает к нашему серверу.
//! `Launcher189 --prepare-only [--java 8|25] [--verify]` — без окна: всё скачать, напечатать команду запуска;
//! с `--verify` ещё и прогнать все классы игры через загрузчик модов (окно игры не открывается).
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod auth;
mod install;
mod skin;
mod update;

use eframe::egui;
use install::{LaunchOpts, Paths, Progress, Shared};
use serde::{Deserialize, Serialize};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

#[derive(Serialize, Deserialize, Clone)]
struct Config {
    nick: String,
    server: String,
    ram_mb: u32,
    /// 25 — основной режим, 8 — запасной
    #[serde(default = "default_java")]
    java: u32,
    /// сборщик мусора для Java 25: "zgc" | "g1"
    #[serde(default = "default_gc")]
    gc: String,
    /// запись профиля JFR в game/bench
    #[serde(default)]
    jfr: bool,
    /// дальность прорисовки по вертикали в чанках (0 — как по горизонтали)
    #[serde(default = "default_vrd")]
    vrd: u32,
    /// ключ аккаунта (из пароля, см. auth.rs) и ник, для которого он посчитан
    /// свой рендерер (эксперимент)
    #[serde(default)]
    renderer: bool,
    #[serde(default)]
    key: String,
    #[serde(default)]
    key_nick: String,
}

fn default_vrd() -> u32 {
    0
}

fn default_gc() -> String {
    "zgc".into()
}

fn default_java() -> u32 {
    25
}

/// Наш сервер на RU (служба mc189 на 2.152.87.39).
const DEFAULT_SERVER: &str = "2.152.87.39:25591";

impl Default for Config {
    fn default() -> Self {
        Self { nick: String::new(), server: DEFAULT_SERVER.into(), ram_mb: 2048, java: 25, gc: default_gc(), jfr: false, vrd: default_vrd(), renderer: false, key: String::new(), key_nick: String::new() }
    }
}

fn config_path() -> PathBuf {
    Paths::new().root.join("launcher.json")
}

fn load_config() -> Config {
    let mut c: Config = std::fs::read(config_path()).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
    // старый адрес по умолчанию (локальный тест) → боевой сервер
    if c.server.trim().is_empty() || c.server == "127.0.0.1:25565" || c.server == "2.152.87.39:25590" {
        c.server = DEFAULT_SERVER.into();
    }
    // server.txt рядом с exe — адрес по умолчанию для раздачи игрокам
    if let Ok(exe) = std::env::current_exe() {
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

fn main() {
    let argv: Vec<String> = std::env::args().collect();
    if argv.iter().any(|a| a == "--prepare-only") {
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
        let t0 = std::time::Instant::now();
        let r = install::install(&p, &paths, java_major);
        let install_ms = t0.elapsed().as_millis();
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
                println!("[time] install {install_ms} мс");
                // то, что игра делает фоном после запуска: полная sha1 файлов, принятых по штампу (docs/FAST-START.md З3)
                let t1 = std::time::Instant::now();
                let (n, bad) = inst.verify.run();
                for l in p.lock().unwrap().log.iter().filter(|l| l.starts_with("Файл повреждён")) {
                    println!("{l}");
                }
                println!("[time] фоновая проверка {} мс: {n} файлов по штампу, испорчено {bad}", t1.elapsed().as_millis());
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
            }
            Err(e) => {
                eprintln!("ОШИБКА: {e}");
                std::process::exit(1);
            }
        }
        return;
    }

    let opts = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default().with_inner_size([480.0, 600.0]).with_resizable(false).with_title("Minecraft 1.8.9"),
        ..Default::default()
    };
    let _ = eframe::run_native("mc189-launcher", opts, Box::new(|cc| Ok(Box::new(App::new(cc)))));
}

struct App {
    cfg: Config,
    prog: Shared,
    busy: Arc<Mutex<bool>>,
    error: Option<String>,
    /// выбранные скин и плащ («64×64») и сообщение о последнем выборе
    skin: Option<String>,
    cape: Option<String>,
    slim: bool,
    skin_msg: Option<(bool, String)>,
    /// пароль, введённый сейчас (не сохраняется — сохраняется только ключ)
    pass: String,
}

impl App {
    fn new(cc: &eframe::CreationContext) -> Self {
        // кириллица: берём системный Segoe UI
        if let Ok(data) = std::fs::read("C:\\Windows\\Fonts\\segoeui.ttf") {
            let mut fonts = egui::FontDefinitions::default();
            fonts.font_data.insert("segoe".into(), Arc::new(egui::FontData::from_owned(data)));
            fonts.families.get_mut(&egui::FontFamily::Proportional).unwrap().insert(0, "segoe".into());
            cc.egui_ctx.set_fonts(fonts);
        }
        cc.egui_ctx.set_visuals(egui::Visuals::dark());
        let g = Paths::new().game();
        Self {
            cfg: load_config(),
            prog: Arc::new(Mutex::new(Progress::default())),
            busy: Arc::new(Mutex::new(false)),
            error: None,
            skin: skin::current(&g, false),
            cape: skin::current(&g, true),
            slim: skin::is_slim(&g),
            skin_msg: None,
            pass: String::new(),
        }
    }

    /// Строка «Скин»/«Плащ»: выбрать файл, убрать.
    fn skin_row(&mut self, ui: &mut egui::Ui, cape: bool, busy: bool) {
        let g = Paths::new().game();
        ui.horizontal(|ui| {
            let cur = if cape { &self.cape } else { &self.skin };
            ui.label(match cur {
                Some(s) => egui::RichText::new(format!("свой, {s}")).color(egui::Color32::LIGHT_GREEN),
                None => egui::RichText::new(if cape { "нет" } else { "обычный (Стив)" }).weak(),
            });
            if ui.add_enabled(!busy, egui::Button::new("Выбрать PNG…")).clicked() {
                if let Some(f) = rfd::FileDialog::new().add_filter("PNG", &["png"]).set_title(if cape { "Плащ (PNG 64×32)" } else { "Скин (PNG 64×64)" }).pick_file() {
                    match skin::set(&g, &f, cape) {
                        Ok(s) => {
                            if cape { self.cape = Some(s) } else { self.skin = Some(s) }
                            self.skin_msg = Some((true, "Готово — увидишь в игре после входа на сервер".into()));
                        }
                        Err(e) => self.skin_msg = Some((false, e)),
                    }
                }
            }
            let has = if cape { self.cape.is_some() } else { self.skin.is_some() };
            if has && ui.add_enabled(!busy, egui::Button::new("Убрать")).clicked() {
                skin::clear(&g, cape);
                if cape { self.cape = None } else { self.skin = None }
            }
        });
    }

    /// Ключ для текущего ника уже есть (пароль вводить не обязательно).
    fn has_key(&self) -> bool {
        !self.cfg.key.is_empty() && self.cfg.key_nick.eq_ignore_ascii_case(&self.cfg.nick)
    }

    fn play(&mut self, ctx: &egui::Context) {
        if !self.pass.is_empty() {
            self.cfg.key = auth::key(&self.cfg.nick, &self.pass);
            self.cfg.key_nick = self.cfg.nick.clone();
            self.pass.clear();
        }
        auth::write(&Paths::new().game(), &self.cfg.nick, &self.cfg.key);
        save_config(&self.cfg);
        *self.busy.lock().unwrap() = true;
        self.error = None;
        let (p, busy, cfg, ctx) = (self.prog.clone(), self.busy.clone(), self.cfg.clone(), ctx.clone());
        std::thread::spawn(move || {
            let paths = Paths::new();
            let ms = || std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0);
            let clicked = ms();
            let r = install::install(&p, &paths, cfg.java).and_then(|inst| {
                let mut c = install::command(&paths, &inst, &LaunchOpts { nick: cfg.nick, server: cfg.server, ram_mb: cfg.ram_mb, gc: cfg.gc, jfr: cfg.jfr, vrd: cfg.vrd, renderer: cfg.renderer });
                let log = paths.root.join("last-game.log");
                if let Ok(mut f) = std::fs::File::create(&log) {
                    // отметки времени запуска (docs/FAST-START.md З4): те же часы, что [boot]/[join] загрузчика и log4j
                    use std::io::Write;
                    let now = ms();
                    let _ = writeln!(f, "[launch] {clicked} Играть нажато\n[launch] {now} запуск Java (проверка файлов {} мс)", now - clicked);
                    if let Ok(f2) = f.try_clone() {
                        c.stdout(f).stderr(f2);
                    }
                }
                c.spawn().map_err(|e| format!("не запустить Java: {e}"))?;
                Ok(inst.verify)
            });
            let verify = {
                let mut g = p.lock().unwrap();
                match r {
                    Ok(v) => {
                        let m = "Игра запущена — подключаемся к серверу".to_string();
                        g.status = m.clone();
                        g.log.push(m);
                        Some(v)
                    }
                    Err(e) => {
                        let m = format!("Ошибка: {e}");
                        g.status = m.clone();
                        g.log.push(m);
                        None
                    }
                }
            };
            *busy.lock().unwrap() = false;
            ctx.request_repaint();
            if let Some(v) = verify {
                // полная проверка файлов, принятых по штампу, — пока игра грузится (docs/FAST-START.md З3)
                let (_, bad) = v.run();
                if bad > 0 {
                    p.lock().unwrap().status = "Найдены повреждённые файлы — перезапусти игру, они скачаются заново".into();
                    ctx.request_repaint();
                }
            }
        });
    }
}

impl eframe::App for App {
    fn update(&mut self, ctx: &egui::Context, _: &mut eframe::Frame) {
        let busy = *self.busy.lock().unwrap();
        if busy {
            ctx.request_repaint_after(std::time::Duration::from_millis(100));
        }
        egui::CentralPanel::default().show(ctx, |ui| {
            ui.add_space(6.0);
            ui.vertical_centered(|ui| {
                ui.heading(egui::RichText::new("Minecraft 1.8.9").size(28.0).strong());
                ui.label(egui::RichText::new("OptiFine · свой загрузчик модов · сервер на Rust").weak());
            });
            ui.add_space(12.0);
            egui::Grid::new("f").num_columns(2).spacing([10.0, 8.0]).show(ui, |ui| {
                ui.label("Ник");
                ui.add_enabled(!busy, egui::TextEdit::singleline(&mut self.cfg.nick).desired_width(260.0).char_limit(16));
                ui.end_row();
                ui.label("Пароль");
                let hint = if self.has_key() { "сохранён — вводить не нужно" } else { "введи пароль (новый ник — придумай)" };
                ui.add_enabled(!busy, egui::TextEdit::singleline(&mut self.pass).password(true).desired_width(260.0).hint_text(hint));
                ui.end_row();
                ui.label("Сервер");
                ui.add_enabled(!busy, egui::TextEdit::singleline(&mut self.cfg.server).desired_width(260.0));
                ui.end_row();
                ui.label("Скин");
                self.skin_row(ui, false, busy);
                ui.end_row();
                if self.skin.is_some() {
                    ui.label("");
                    if ui.add_enabled(!busy, egui::Checkbox::new(&mut self.slim, "тонкие руки (как у Алекс)")).changed() {
                        skin::set_slim(&Paths::new().game(), self.slim);
                    }
                    ui.end_row();
                }
                ui.label("Плащ");
                self.skin_row(ui, true, busy);
                ui.end_row();
                if let Some((ok, m)) = &self.skin_msg {
                    ui.label("");
                    ui.label(egui::RichText::new(m).small().color(if *ok { egui::Color32::LIGHT_GREEN } else { egui::Color32::LIGHT_RED }));
                    ui.end_row();
                }
                ui.label("Память");
                ui.add_enabled(!busy, egui::Slider::new(&mut self.cfg.ram_mb, 1024..=8192).step_by(512.0).suffix(" МБ"));
                ui.end_row();
                ui.label("Java");
                ui.add_enabled_ui(!busy, |ui| {
                    ui.horizontal(|ui| {
                        ui.radio_value(&mut self.cfg.java, 25, "25 (быстрее)");
                        ui.radio_value(&mut self.cfg.java, 8, "8 (запасная)");
                    });
                });
                ui.end_row();
                if self.cfg.java >= 25 {
                    ui.label("Сборщик");
                    ui.add_enabled_ui(!busy, |ui| {
                        ui.horizontal(|ui| {
                            ui.radio_value(&mut self.cfg.gc, "zgc".to_string(), "ZGC (ровнее)");
                            ui.radio_value(&mut self.cfg.gc, "g1".to_string(), "G1 (выше средний)");
                        });
                    });
                    ui.end_row();
                    ui.label("Профиль");
                    ui.add_enabled(!busy, egui::Checkbox::new(&mut self.cfg.jfr, "писать JFR в папку bench"));
                    ui.end_row();
                    ui.label("Вертикаль");
                    ui.add_enabled_ui(!busy, |ui| {
                        egui::ComboBox::from_id_salt("vrd")
                            .selected_text(if self.cfg.vrd == 0 { "как по горизонтали".to_string() } else { format!("{} чанков", self.cfg.vrd) })
                            .show_ui(ui, |ui| {
                                for v in [8u32, 12, 16, 24, 32, 0] {
                                    let t = if v == 0 { "как по горизонтали".to_string() } else { format!("{v} чанков") };
                                    ui.selectable_value(&mut self.cfg.vrd, v, t);
                                }
                            });
                    });
                    ui.end_row();
                }
                ui.label("Рендерер");
                ui.add_enabled(!busy, egui::Checkbox::new(&mut self.cfg.renderer, "свой (эксперимент; с OptiFine выключится)"));
                ui.end_row();
            });
            ui.add_space(12.0);
            let pass_ok = if self.pass.is_empty() { self.has_key() } else { self.pass.chars().count() >= auth::MIN_LEN };
            let ok = valid_nick(&self.cfg.nick) && pass_ok;
            ui.vertical_centered(|ui| {
                let btn = egui::Button::new(egui::RichText::new(if busy { "Подготовка…" } else { "ИГРАТЬ" }).size(22.0).strong())
                    .min_size(egui::vec2(220.0, 48.0))
                    .fill(egui::Color32::from_rgb(46, 125, 50));
                if ui.add_enabled(!busy && ok, btn).clicked() {
                    self.play(ctx);
                }
                if !valid_nick(&self.cfg.nick) {
                    ui.label(egui::RichText::new("Ник: 3–16 символов, латиница, цифры, _").color(egui::Color32::LIGHT_RED).small());
                } else if !pass_ok {
                    ui.label(egui::RichText::new(format!("Пароль: не короче {} символов. Первый вход с новым ником его запомнит", auth::MIN_LEN))
                        .color(egui::Color32::LIGHT_RED).small());
                }
            });
            ui.add_space(8.0);
            let g = self.prog.lock().unwrap();
            ui.label(&g.status);
            if g.total > 0 {
                ui.add(egui::ProgressBar::new(g.done as f32 / g.total as f32).show_percentage());
            }
            egui::ScrollArea::vertical().max_height(90.0).stick_to_bottom(true).show(ui, |ui| {
                for l in g.log.iter().rev().take(30).collect::<Vec<_>>().into_iter().rev() {
                    ui.label(egui::RichText::new(l).small().weak());
                }
            });
            drop(g);
            ui.with_layout(egui::Layout::bottom_up(egui::Align::LEFT), |ui| {
                ui.horizontal(|ui| {
                    if ui.small_button("Папка OptiFine").clicked() {
                        let d = Paths::new().optifine_dir();
                        std::fs::create_dir_all(&d).ok();
                        let _ = std::process::Command::new("explorer").arg(d).spawn();
                    }
                    if ui.small_button("Скачать OptiFine").clicked() {
                        // официальная страница скачивания нужной версии; файл ляжет в «Загрузки», лаунчер найдёт его сам
                        let _ = std::process::Command::new("explorer").arg("https://optifine.net/adloadx?f=OptiFine_1.8.9_HD_U_M5.jar").spawn();
                    }
                    if ui.small_button("Замеры").clicked() {
                        let d = Paths::new().game().join("bench");
                        std::fs::create_dir_all(&d).ok();
                        let _ = std::process::Command::new("explorer").arg(d).spawn();
                    }
                    if ui.small_button("Папка игры").clicked() {
                        let d = Paths::new().game();
                        std::fs::create_dir_all(&d).ok();
                        let _ = std::process::Command::new("explorer").arg(d).spawn();
                    }
                });
            });
        });
    }
}
