mod accounts;
mod auth;
mod install;
mod net;
mod skin;
use eframe::egui;
use install::{Paths, Res, Shared};
use serde::{Deserialize, Serialize};
use std::net::ToSocketAddrs;

#[derive(Clone, Serialize, Deserialize)]
struct Settings {
    nick: String,
    server: String,
    remember: bool,
}
impl Default for Settings {
    fn default() -> Self {
        Self {
            nick: String::new(),
            server: "127.0.0.1:25699".into(),
            remember: false,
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
    fn save(&self, paths: &Paths) -> Res<()> {
        std::fs::create_dir_all(&paths.root).map_err(|e| e.to_string())?;
        std::fs::write(
            paths.root.join("settings.json"),
            serde_json::to_vec_pretty(self).unwrap(),
        )
        .map_err(|e| e.to_string())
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
    (3..=16).contains(&n.len()) && n.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}
fn play(s: Settings, password: String, register: bool, p: Shared) -> Res<()> {
    if !valid(&s.nick) {
        return Err(accounts::text("nick"));
    }
    let paths = Paths::new()?;
    let addr = s.endpoint()?;
    let entry = keyring::Entry::new("Cadance26", &s.nick.to_ascii_lowercase())
        .map_err(|e| e.to_string())?;
    let key = if password.is_empty() && !register && s.remember {
        entry.get_password().map_err(|_| "Введите пароль")?
    } else {
        if password.chars().count() < auth::MIN_LEN {
            return Err("Нужно не менее четырёх символов".into());
        }
        auth::key(&s.nick, &password)
    };
    drop(password);
    accounts::ask(
        if register { "register" } else { "login" },
        serde_json::json!({"nick":s.nick,"key":key}),
    )
    .map_err(|e| accounts::text(&e))?;
    if s.remember {
        entry.set_password(&key).map_err(|e| e.to_string())?;
    } else {
        match entry.delete_credential() {
            Ok(()) | Err(keyring::Error::NoEntry) => {}
            Err(e) => return Err(e.to_string()),
        }
    }
    s.save(&paths)?;
    let mut cmd = install::prepare(&p, &paths, &s.nick, &addr.to_string())?;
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
    settings: Settings,
    password: String,
    progress: Shared,
    worker: Option<std::thread::JoinHandle<Res<()>>>,
    message: String,
}
impl eframe::App for App {
    fn update(&mut self, ctx: &egui::Context, _: &mut eframe::Frame) {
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
                ui.add_space(8.);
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
            Ok(Box::new(App {
                skin: skin::Choice::new(&paths.game()),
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
        assert_eq!(s.as_object().unwrap().len(), 3);
        assert!(s.get("key").is_none());
    }
}
