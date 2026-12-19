#![cfg_attr(all(not(debug_assertions), not(test)), windows_subsystem = "windows")]
#[allow(dead_code)] // API окна W2-launcher-ui (смена пароля, выход, «Забыть»)
mod accounts;
#[allow(dead_code)]
mod auth;
#[allow(dead_code)]
mod home;
#[allow(dead_code)] // 3D-модель игрока: подключит окно W2-launcher-ui
mod hero;
#[allow(dead_code)] // API окна W2-launcher-ui (установка, починка, команда запуска)
mod install;
mod modes;
mod net;
#[allow(dead_code)]
mod report;
#[allow(dead_code)]
mod settings;
#[allow(dead_code)]
mod trouble;
#[allow(dead_code)]
mod remember;
#[allow(dead_code)]
mod skin;
use eframe::egui;
use install::{Paths, Res, Shared};
use serde::{Deserialize, Serialize};
use std::net::ToSocketAddrs;
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
struct Settings {
    nick: String,
    server: String,
    remember: bool,
    /// автонастройка качества (-Dhonoka.auto, галочка «auto» Cadance 1.8.9)
    auto: bool,
    /// выбранный режим (modes.rs)
    mode: String,
}
impl Default for Settings {
    fn default() -> Self {
        Self {
            nick: String::new(),
            server: "127.0.0.1:25699".into(),
            remember: false,
            auto: true,
            mode: String::new(),
        }
    }
}
impl Settings {
    fn load(paths: &Paths) -> Self {
        std::fs::read(paths.root.join("settings.json"))
            .ok()
            .and_then(|v| serde_json::from_slice(&v).ok())
            .unwrap_or_default()
    }
    /// Слиянием: «remembered» и «session» в том же файле ведёт remember.rs.
    fn save(&self, paths: &Paths) -> Res<()> {
        std::fs::create_dir_all(&paths.root).map_err(|e| e.to_string())?;
        let f = paths.root.join("settings.json");
        let mut v = std::fs::read(&f)
            .ok()
            .and_then(|b| serde_json::from_slice::<serde_json::Value>(&b).ok())
            .filter(|v| v.is_object())
            .unwrap_or_else(|| serde_json::json!({}));
        if let serde_json::Value::Object(m) = serde_json::to_value(self).unwrap() {
            for (k, x) in m {
                v[k] = x;
            }
        }
        std::fs::write(f, serde_json::to_vec_pretty(&v).unwrap()).map_err(|e| e.to_string())
    }
    /// Ключи Java для игры: автонастройка, режим сразу из лобби, прогон без человека (CADANCE_PILOT, docs/PILOT.md).
    fn launch_flags(&self, root: &Path) -> Vec<String> {
        let mut f = vec![format!("-Dhonoka.auto={}", self.auto as u8)];
        if !self.mode.is_empty() {
            let m = modes::pick(root, &self.mode);
            if m.server == self.server.trim() && !m.go.is_empty() {
                f.push(format!("-Dhonoka.go={}", m.go));
            }
        }
        if let Ok(p) = std::env::var("CADANCE_PILOT") {
            if !p.is_empty() && p.len() <= 200 && p.bytes().all(|b| b.is_ascii_alphanumeric() || b",=._".contains(&b)) {
                f.push(format!("-Dhonoka.pilot={p}"));
            }
        }
        f
    }
    fn endpoint(&self) -> Res<std::net::SocketAddr> {
        self.server
            .to_socket_addrs()
            .map_err(|_| "Проверьте адрес и порт")?
            .find(|a| a.port() != 0)
            .ok_or("Сервер не найден".into())
    }
}
fn valid(n: &str) -> bool {
    auth::valid_nick(n)
}
/// «Подобрать заново»: загрузчик (Quality.java) при следующем запуске подберёт качество с чистого листа.
fn auto_fresh(game: &Path) -> Res<()> {
    std::fs::create_dir_all(game).map_err(|e| e.to_string())?;
    std::fs::write(game.join(".cadance-auto"), "fresh=1\n").map_err(|e| e.to_string())
}
fn play(s: Settings, password: String, register: bool, p: Shared) -> Res<()> {
    if !valid(&s.nick) {
        return Err(accounts::text("nick"));
    }
    let paths = Paths::new()?;
    let addr = s.endpoint()?;
    // вход и запомненные аккаунты — remember.rs (окно с повтором пароля и «Забыть» — W2-launcher-ui)
    let st = remember::Store::new(&paths.root);
    let ses = if register {
        st.register(&s.nick, &password, &password)?
    } else {
        st.login(&s.nick, &password)?
    };
    drop(password);
    if !s.remember {
        st.forget(&ses.nick)?;
    }
    let key = ses.key;
    s.save(&paths)?;
    let flags = s.launch_flags(&paths.root);
    let mut cmd = install::prepare(&p, &paths, &s.nick, &addr.to_string(), &flags)?;
    let ip = match addr.ip() {
        std::net::IpAddr::V4(v) => v.to_string(),
        std::net::IpAddr::V6(v) => v
            .segments()
            .iter()
            .map(|x| format!("{x:x}"))
            .collect::<Vec<_>>()
            .join(":"),
    };
    // вывод игры (и всё, что было до log4j: premain загрузчика, «Disabled …», VerifyError) — в файл, не в консоль
    let logs = paths.game().join("logs");
    std::fs::create_dir_all(&logs).map_err(|e| e.to_string())?;
    let log = logs.join("cadance26-game.log");
    if log.is_file() {
        let _ = std::fs::rename(&log, logs.join("cadance26-game.prev.log"));
    }
    let out = std::fs::File::create(&log).map_err(|e| format!("{}: {e}", log.display()))?;
    let err = out.try_clone().map_err(|e| e.to_string())?;
    let mut child = cmd
        .stdout(std::process::Stdio::from(out))
        .stderr(std::process::Stdio::from(err))
        .env("HOKA26_NAME", &s.nick)
        .env("HOKA26_KEY", key)
        .env("HOKA26_IP", ip)
        .env("HOKA26_PORT", addr.port().to_string())
        .spawn()
        .map_err(|e| e.to_string())?;
    p.lock().unwrap().status = "Игра запущена".into();
    let exit = child.wait().map_err(|e| e.to_string())?;
    if !exit.success() {
        return Err(format!("Игра завершилась с ошибкой {exit} (журнал: {})", log.display()));
    }
    Ok(())
}

struct App {
    skin: skin::Choice,
    modes: Arc<Mutex<Vec<modes::Mode>>>,
    playing: Arc<AtomicBool>,
    game: std::path::PathBuf,
    settings: Settings,
    password: String,
    progress: Shared,
    worker: Option<std::thread::JoinHandle<Res<()>>>,
    message: String,
}
impl eframe::App for App {
    fn update(&mut self, ctx: &egui::Context, _: &mut eframe::Frame) {
        self.playing.store(self.worker.is_some(), Ordering::Relaxed);
        if self.worker.as_ref().is_some_and(|t| t.is_finished()) {
            self.message = match self.worker.take().unwrap().join() {
                Ok(Ok(())) => "Игра закрыта".into(),
                Ok(Err(e)) => e,
                Err(_) => "Ошибка установки".into(),
            };
        }
        egui::CentralPanel::default().show(ctx, |ui| {
            ui.add_space(18.);
            ui.horizontal(|ui| {
                ui.heading(egui::RichText::new("Cadance").size(31.).strong());
                ui.colored_label(egui::Color32::from_rgb(113, 216, 208), "HONOKA  /  26.4.1");
            });
            ui.add_space(18.);
            ui.add_enabled_ui(self.worker.is_none(), |ui| {
                ui.set_width(ui.available_width());
                ui.label("Ник Honoka");
                ui.add(
                    egui::TextEdit::singleline(&mut self.settings.nick)
                        .desired_width(f32::INFINITY),
                );
                ui.label("Пароль");
                ui.add(
                    egui::TextEdit::singleline(&mut self.password)
                        .password(true)
                        .hint_text("Оставьте пустым для сохранённого входа")
                        .desired_width(f32::INFINITY),
                );
                ui.checkbox(
                    &mut self.settings.remember,
                    "Запомнить вход на этом компьютере",
                );
                ui.horizontal(|ui| {
                    let was = self.settings.auto;
                    ui.checkbox(&mut self.settings.auto, "Автонастройка графики");
                    let again = ui.add_enabled(self.settings.auto, egui::Button::new("Подобрать заново")).clicked();
                    if again || (self.settings.auto && !was) {
                        self.message = match auto_fresh(&self.game) {
                            Ok(()) => "Качество подберётся заново при запуске".into(),
                            Err(e) => e,
                        };
                    }
                });
                ui.add_space(8.);
                let list = self.modes.lock().unwrap().clone();
                let cur = list.iter().find(|m| m.id == self.settings.mode).map_or("Свой адрес", |m| m.name.as_str()).to_string();
                egui::ComboBox::from_label("Режим").selected_text(cur).show_ui(ui, |ui| {
                    for m in &list {
                        let t = match m.online {
                            Some(n) => format!("{} · {n}", m.name),
                            None => m.name.clone(),
                        };
                        if ui.selectable_label(self.settings.mode == m.id, t).clicked() {
                            self.settings.mode = m.id.clone();
                            self.settings.server = m.server.clone();
                        }
                    }
                });
                ui.label("Сервер и порт");
                ui.add(
                    egui::TextEdit::singleline(&mut self.settings.server)
                        .desired_width(f32::INFINITY),
                );
                self.skin.ui(ui, &mut self.message);
                ui.add_space(16.);
                ui.horizontal(|ui| {
                    let login = ui
                        .add_sized([145., 34.], egui::Button::new("Войти и играть"))
                        .clicked();
                    let register = ui
                        .add_sized([180., 34.], egui::Button::new("Зарегистрироваться"))
                        .clicked();
                    if login || register {
                        let s = self.settings.clone();
                        let password = std::mem::take(&mut self.password);
                        self.progress = Default::default();
                        let p = self.progress.clone();
                        self.worker =
                            Some(std::thread::spawn(move || play(s, password, register, p)));
                    }
                });
            });
            ui.add_space(14.);
            if self.worker.is_some() {
                let g = self.progress.lock().unwrap();
                ui.label(if g.status.is_empty() {
                    "Проверка аккаунта"
                } else {
                    &g.status
                });
                if g.total > 0 {
                    ui.add(egui::ProgressBar::new(g.done as f32 / g.total as f32));
                }
                ctx.request_repaint_after(std::time::Duration::from_millis(150));
            } else {
                ui.label(&self.message);
            }
        });
    }
}
fn main() -> Res<()> {
    let paths = Paths::new()?;
    let settings = Settings::load(&paths);
    if std::env::args().any(|a| a == "--prepare-only") {
        let command = install::prepare(
            &Default::default(),
            &paths,
            if valid(&settings.nick) {
                &settings.nick
            } else {
                "TestPlayer"
            },
            &settings.endpoint()?.to_string(),
            &settings.launch_flags(&paths.root),
        )?;
        println!(
            "{}",
            std::iter::once(command.get_program())
                .chain(command.get_args())
                .map(|a| format!("\"{}\"", a.to_string_lossy()))
                .collect::<Vec<_>>()
                .join(" ")
        );
        return Ok(());
    }
    let options = eframe::NativeOptions {
        viewport: egui::ViewportBuilder::default()
            .with_inner_size([460., 470.])
            .with_min_inner_size([385., 440.]),
        ..Default::default()
    };
    eframe::run_native(
        "Cadance 26",
        options,
        Box::new(move |_| {
            let playing = Arc::new(AtomicBool::new(false));
            Ok(Box::new(App {
                skin: skin::Choice::new(&paths.game()),
                modes: modes::poll(paths.root.clone(), playing.clone()),
                playing,
                game: paths.game(),
                settings,
                password: String::new(),
                progress: Default::default(),
                worker: None,
                message: String::new(),
            }))
        }),
    )
    .map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn defaults() {
        assert_eq!(
            Settings::default().endpoint().unwrap().to_string(),
            "127.0.0.1:25699"
        );
        assert!(!valid("a b"));
        assert!(valid("Test_1"));
    }
    #[test]
    fn offline_id() {
        assert_eq!(
            install::offline_uuid("Steve"),
            "5627dd98e6be3c21b8a8e92344183641"
        );
    }
    #[test]
    fn settings_no_key() {
        let s = serde_json::to_value(Settings::default()).unwrap();
        assert_eq!(s.as_object().unwrap().len(), 5);
        assert!(s.get("key").is_none());
    }
    #[test]
    fn flags_and_fresh() {
        let root = std::env::temp_dir().join(format!("cadance26-flags-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let mut s = Settings::default();
        assert_eq!(s.launch_flags(&root), ["-Dhonoka.auto=1"]);
        s.auto = false;
        s.mode = "cham".into();
        s.server = "cham.mc-ru.org:25565".into();
        std::fs::create_dir_all(root.join("launcher")).unwrap();
        std::fs::write(
            root.join("launcher/modes26.json"),
            r#"{"modes":[{"id":"sao","name":"Лобби","server":"cham.mc-ru.org:25565","go":""},{"id":"cham","name":"Хамелеон","server":"cham.mc-ru.org:25565","go":"cham"}]}"#,
        )
        .unwrap();
        assert_eq!(s.launch_flags(&root), ["-Dhonoka.auto=0", "-Dhonoka.go=cham"]);
        s.server = "127.0.0.1:1".into(); // свой адрес — без перехода
        assert_eq!(s.launch_flags(&root).len(), 1);
        auto_fresh(&root.join("game")).unwrap();
        assert_eq!(std::fs::read_to_string(root.join("game/.cadance-auto")).unwrap(), "fresh=1\n");
        // сохранение не трогает поля remember.rs
        std::fs::write(root.join("settings.json"), r#"{"remembered":["a_b"],"session":"A_b"}"#).unwrap();
        let paths = Paths { root: root.clone() };
        s.save(&paths).unwrap();
        let v: serde_json::Value = serde_json::from_slice(&std::fs::read(root.join("settings.json")).unwrap()).unwrap();
        assert_eq!((v["session"].as_str(), v["auto"].as_bool()), (Some("A_b"), Some(false)));
        let _ = std::fs::remove_dir_all(&root);
    }
}
