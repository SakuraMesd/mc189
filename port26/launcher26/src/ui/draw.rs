//! Кадр окна: раскладка, нажатия и рисование — координаты и цвета Ui.java / style.css Cadance (окно 1180×664).
use super::look::*;
use super::{App, Field, Screen};
use eframe::egui::{self, Color32, Id, Key, Painter, Rect, Sense, Vec2};
use std::sync::atomic::Ordering;
use std::time::Duration;

const SRV: [&str; 3] = ["srv0", "srv1", "srv2"];
const HERO: (f32, f32, f32, f32) = (195.5, 90.5, 575., 767.);
const AUTH_BASE: f32 = 462.2;
const REG_BASE: f32 = 444.2;

/// Кнопка: (наведена, нажата).
#[derive(Default, Clone, Copy)]
struct Hit {
    hover: bool,
    click: bool,
    down: bool,
    drag: Option<f32>,
}

fn approach(v: f32, t: f32, step: f32) -> f32 {
    if v < t {
        (v + step).min(t)
    } else {
        (v - step).max(t)
    }
}

/// Поле ввода Cadance: тёмная заливка, рамка 2 px (в фокусе — голубая) и подсветка снаружи.
#[allow(clippy::too_many_arguments)]
fn field(ui: &mut egui::Ui, id: &str, s: &mut String, r: Rect, pad_y: i8, password: bool, hint: &str, on: bool, limit: usize) -> egui::Response {
    let id = Id::new(id);
    let p = ui.painter().clone();
    let foc = ui.memory(|m| m.has_focus(id));
    if foc {
        let c = rgba(0x3a80ff, 0.22);
        fill(&p, r.min.x - 2., r.min.y - 2., r.width() + 4., 2., c);
        fill(&p, r.min.x - 2., r.max.y, r.width() + 4., 2., c);
        fill(&p, r.min.x - 2., r.min.y, 2., r.height(), c);
        fill(&p, r.max.x, r.min.y, 2., r.height(), c);
    }
    p.rect_filled(r, 0., rgba(0x040a24, 0.86));
    let e = if foc { ACCENT } else { EDGE_DIM };
    fill(&p, r.min.x, r.min.y, r.width(), 2., e);
    fill(&p, r.min.x, r.max.y - 2., r.width(), 2., e);
    fill(&p, r.min.x, r.min.y, 2., r.height(), e);
    fill(&p, r.max.x - 2., r.min.y, 2., r.height(), e);
    let s_empty = s.is_empty();
    let t = egui::TextEdit::singleline(s)
        .id(id)
        .frame(false)
        .font(f(18.))
        .text_color(TEXT)
        .margin(egui::Margin { left: 14, right: 14, top: pad_y, bottom: pad_y })
        .password(password)
        .interactive(on)
        .char_limit(limit);
    // бледная подсказка в пустом поле — как PF.hint 1.8.9: на 2 px правее текста, по середине высоты
    if !hint.is_empty() && s_empty {
        text(&p, hint, f(16.), MUTED, r.min.x + 16., r.min.y + (r.height() - 17.) / 2.);
    }
    ui.put(r, t)
}

impl App {
    pub fn frame(&mut self, ctx: &egui::Context) {
        self.asked();
        let now = ctx.input(|i| i.time);
        let dt = ((now - self.last_t) as f32).clamp(0., 0.1);
        self.last_t = now;
        let wait = self.run.wait.load(Ordering::SeqCst);
        if wait != self.waited {
            self.waited = wait;
            self.home_hero.pause(wait);
            self.prof_hero.pause(wait);
        }
        // пока идёт подготовка или вход — опрос раз в 150 мс (status/poll app.js); пока открыта игра — только по событиям
        if self.busy() || self.asking.is_some() {
            ctx.request_repaint_after(Duration::from_millis(150));
        }
        if !self.shot && self.screen == Screen::Main && self.page == "settings" {
            self.auto_level = self.read_auto_level();
        }
        // после перехода, пока окно сворачивается и возвращает размер, — пустое прозрачное, без интерфейса лаунчера
        if let Some(u) = self.blank_until {
            if std::time::Instant::now() < u {
                egui::CentralPanel::default().frame(egui::Frame::NONE).show(ctx, |_| {});
                ctx.request_repaint_after(Duration::from_millis(50));
                return;
            }
            self.blank_until = None;
        }
        // окно загрузки после «Играть» (boot.rs): портал от кнопки → экран загрузки → перетекание в окно игры
        let mut boot = *self.run.boot.lock().unwrap();
        if let Some(b) = boot.as_mut() {
            use super::boot as bt;
            let t = std::time::Instant::now();
            bt::step(b, &self.paths.game_log(), &self.paths.root, t);
            if b.home.is_none() {
                b.home = ctx.input(|i| i.viewport().outer_rect);
                // поверх всех: окно игры появляется ПОД окном загрузки (пустое и с рамкой — его не видно)
                ctx.send_viewport_cmd(egui::ViewportCommand::WindowLevel(egui::WindowLevel::AlwaysOnTop));
            }
            let lk = bt::look(b, t);
            if lk.done {
                *self.run.boot.lock().unwrap() = None;
                ctx.set_transform_layer(egui::LayerId::background(), egui::emath::TSTransform::IDENTITY);
                ctx.send_viewport_cmd(egui::ViewportCommand::WindowLevel(egui::WindowLevel::Normal));
                // свой размер — до сворачивания и ещё раз при разворачивании (свёрнутому Windows размер не меняет)
                self.home_rect = b.home;
                // стать прозрачной точкой 1×1 на своём месте: мгновенно, без анимации сворачивания Windows. Не прятать и не
                // уводить за экран: скрытое окно не обновляется, а −32000 Windows считает свёрнутым — лаунчер не вернулся бы
                ctx.send_viewport_cmd(egui::ViewportCommand::InnerSize(egui::vec2(1., 1.)));
                self.boot_min = true;
                self.blank_until = Some(std::time::Instant::now() + Duration::from_millis(600));
            } else {
                if let (Some(k), Some(g), Some(h)) = (lk.morph, b.game, b.screen.or(b.home)) {
                    let ppp = ctx.input(|i| i.viewport().native_pixels_per_point).unwrap_or(1.);
                    let r = bt::morph_rect(h, g, ppp, k);
                    ctx.send_viewport_cmd(egui::ViewportCommand::OuterPosition(r.min));
                    ctx.send_viewport_cmd(egui::ViewportCommand::InnerSize(r.size()));
                }
                if let Some(g) = self.run.boot.lock().unwrap().as_mut() {
                    *g = *b;
                }
                let status = if self.busy() { self.run.prog.lock().unwrap().status.clone() } else { String::new() };
                // где сейчас лаунчер внутри окна (окно уже на весь экран — смещение до его прежнего места)
                let inner = ctx.input(|i| i.viewport().inner_rect);
                let off = match (b.home, inner) {
                    (Some(h), Some(i)) if lk.morph.is_none() => h.min - i.min,
                    _ => egui::Vec2::ZERO,
                };
                let under = lk.portal < 1.;
                ctx.set_transform_layer(
                    egui::LayerId::background(),
                    if under { egui::emath::TSTransform::from_translation(off) } else { egui::emath::TSTransform::IDENTITY },
                );
                egui::CentralPanel::default().frame(egui::Frame::NONE).show(ctx, |ui| {
                    // пока портал раскрывается — под ним сам лаунчер на своём месте
                    if under {
                        self.draw(ui, dt);
                    }
                    let p = ui.ctx().layer_painter(egui::LayerId::new(egui::Order::Foreground, egui::Id::new("boot")));
                    let r = ui.ctx().screen_rect();
                    bt::paint(ctx, &p, &mut self.tex, r, r.min + off + bt::PLAY_AT.to_vec2(), &lk, now, &status);
                });
                let anim = lk.portal < 1. || lk.show < 1. || b.frame.is_some();
                if anim { ctx.request_repaint() } else { ctx.request_repaint_after(Duration::from_millis(33)) }
                return;
            }
        }
        if self.boot_min && !wait {
            self.boot_min = false;
            if let Some(h) = self.home_rect {
                ctx.send_viewport_cmd(egui::ViewportCommand::InnerSize(h.size()));
                ctx.send_viewport_cmd(egui::ViewportCommand::OuterPosition(h.min));
            }
            ctx.send_viewport_cmd(egui::ViewportCommand::Minimized(false));
            ctx.send_viewport_cmd(egui::ViewportCommand::Focus);
        }
        // пока идёт игра после перехода — окно-точка пустое и прозрачное
        if self.boot_min {
            egui::CentralPanel::default().frame(egui::Frame::NONE).show(ctx, |_| {});
            return;
        }
        // вернуть свой размер и место после перехода в окно игры: пока не совпадёт (до 3 с)
        if let Some(h) = self.home_rect {
            let now_r = ctx.input(|i| i.viewport().inner_rect);
            let minimized = self.boot_min || ctx.input(|i| i.viewport().minimized).unwrap_or(false);
            let ok = now_r.is_some_and(|r| (r.width() - h.width()).abs() < 1. && (r.height() - h.height()).abs() < 1. && (r.min - h.min).length() < 2.);
            if ok {
                self.home_rect = None;
            } else if !minimized {
                ctx.send_viewport_cmd(egui::ViewportCommand::InnerSize(h.size()));
                ctx.send_viewport_cmd(egui::ViewportCommand::OuterPosition(h.min));
                ctx.request_repaint_after(Duration::from_millis(100));
            }
        }
        egui::CentralPanel::default().frame(egui::Frame::NONE).show(ctx, |ui| self.draw(ui, dt));
    }

    fn hit(&mut self, ui: &egui::Ui, id: &'static str, r: Rect, vis: bool, on: bool) -> Hit {
        if !vis {
            self.hover.insert(id, false);
            return Hit::default();
        }
        let sense = if !on {
            Sense::hover()
        } else if id == "ram" {
            Sense::click_and_drag()
        } else {
            Sense::click()
        };
        let resp = ui.interact(r, Id::new(id), sense);
        let h = Hit {
            hover: resp.hovered() || resp.is_pointer_button_down_on(),
            click: on && resp.clicked(),
            down: on && resp.is_pointer_button_down_on(),
            drag: (on && resp.is_pointer_button_down_on()).then(|| resp.interact_pointer_pos().map(|p| p.x)).flatten(),
        };
        if h.hover && on && !id.starts_with("w_") {
            ui.ctx().set_cursor_icon(egui::CursorIcon::PointingHand);
        }
        self.hover.insert(id, h.hover);
        h
    }
    fn hov(&self, id: &str) -> bool {
        self.hover.get(id).copied().unwrap_or(false)
    }
    fn an(&self, id: &str) -> [f32; 2] {
        self.anim.get(id).copied().unwrap_or([0., 0.])
    }

    /// Плавные переходы (transition в style.css).
    fn animate(&mut self, ctx: &egui::Context, dt: f32, ids: &[(&'static str, bool)]) {
        let mut moving = false;
        for &(id, on) in ids {
            let hover = self.hov(id);
            let down = self.down == Some(id);
            let (ta, tb, dur) = if let Some(p) = id.strip_prefix("nav_") {
                (if p == self.page { 1. } else if hover { 0.42 } else { 0. }, 0., 0.15)
            } else if id.starts_with("srv") {
                (if hover { 1. } else { 0. }, 0., 0.15)
            } else {
                (if !on { 0. } else if down { 0.375 } else if hover { 1. } else { 0. }, if on && hover { 1. } else { 0. }, if down { 0.08 } else { 0.22 })
            };
            let cur = self.an(id);
            let n = if self.shot {
                [ta, tb]
            } else {
                [approach(cur[0], ta, dt / dur), approach(cur[1], tb, dt / if id.starts_with("srv") || id.starts_with("nav_") { dur } else { 0.22 })]
            };
            if n != cur {
                moving = true;
                self.anim.insert(id, n);
            }
        }
        if moving {
            ctx.request_repaint();
        }
    }

    fn draw(&mut self, ui: &mut egui::Ui, dt: f32) {
        let ctx = ui.ctx().clone();
        let p = ui.painter().clone();
        // фон окна: тёмно-синий и картинка со ступенчатыми углами
        let bg = self.tex.get(&ctx, "bg", |t, s| {
            let mut c = Px::new(W, H, s);
            let inside = in_step(5., 5., W - 10., H - 10., 6.);
            c.fill(&inside, &|_, _| c4(NAVY), 1);
            let img = t.src("bg", BG).clone();
            c.cover(&img, 5., 5., W - 10., H - 10., 0.5, 0.5, &inside);
            c.image()
        });
        image(&p, bg, rect(0., 0., W, H), WHITE);

        // шапка: перетаскивание окна, свернуть, закрыть
        let top = ui.interact(rect(5., 5., 1170., 54.), Id::new("drag"), Sense::click_and_drag());
        if top.drag_started() {
            ctx.send_viewport_cmd(egui::ViewportCommand::StartDrag);
        }
        let wmin = self.hit(ui, "w_min", rect(1081., 15., 40., 34.), true, true);
        let wclose = self.hit(ui, "w_close", rect(1127., 15., 40., 34.), true, true);
        if wmin.click {
            ctx.send_viewport_cmd(egui::ViewportCommand::Minimized(true));
        }
        if wclose.click {
            ctx.send_viewport_cmd(egui::ViewportCommand::Close);
        }
        fill(&p, 5., 5., 1170., 54., veil());
        let logo = self.tex.img(&ctx, "logo", LOGO, 52., 52.);
        image(&p, logo, rect(25., 6., 52., 52.), WHITE);
        text(&p, "Cadance", b(30.), EDGE_DIM, 89., 18.5);
        text(&p, "Cadance", b(30.), WHITE, 87., 16.5);
        for (id, h, src, x) in [("w_min", wmin, W_MIN, 1081.), ("w_close", wclose, W_CLOSE, 1127.)] {
            if h.hover {
                fill(&p, x, 15., 40., 34., if id == "w_close" { hex(0xd63a48) } else { hex(0x1a3896) });
            }
            let t = self.tex.img(&ctx, id, src, 16., 16.);
            image(&p, t, rect(x + 12., 24., 16., 16.), WHITE);
        }

        if self.screen == Screen::Main {
            self.draw_main(ui, &p, dt);
        } else {
            self.draw_auth(ui, &p, dt);
        }

        // рамка окна поверх всего (#app::after)
        let ring = self.tex.get(&ctx, "ring", |_, s| {
            let mut c = Px::new(W, H, s);
            let (outer, inner) = (in_step(0., 0., W, H, 6.), in_step(5., 5., W - 10., H - 10., 6.));
            let g = linear(145., 0., 0., W, H, vec![(0., hex(0x427de0)), (0.56, hex(0x263f92)), (1., hex(0x4f87e4))]);
            c.fill(&|x, y| outer(x, y) && !inner(x, y), &g, 1);
            c.image()
        });
        image(&p, ring, rect(0., 0., W, H), WHITE);
    }

    // ---------------------------------------------------------------- главная, профиль, настройки, режимы

    fn draw_main(&mut self, ui: &mut egui::Ui, p: &Painter, dt: f32) {
        let ctx = ui.ctx().clone();
        let busy = self.busy();
        let trouble = self.run.trouble.lock().unwrap().clone();
        let modes = self.modes.lock().unwrap().clone();
        let chosen = self.mode();
        // ---- нажатия
        let mut ids: Vec<(&'static str, bool)> = vec![];
        for (i, pg) in ["home", "profile", "settings"].into_iter().enumerate() {
            let id = ["nav_home", "nav_profile", "nav_settings"][i];
            if self.hit(ui, id, rect(13., 73. + 110. * i as f32, 90., 96.), true, true).click {
                self.page = pg;
                self.advanced = false;
            }
            ids.push((id, true));
        }
        let home = self.page == "home";
        let stage = rect(111., 61., 744., 590.);
        if home {
            // герой — под кнопкой и строкой состояния (и не перехватывает наведение на «Играть»)
            let mut child = ui.new_child(egui::UiBuilder::new().max_rect(rect(HERO.0, HERO.1, HERO.2, HERO.3)));
            child.set_clip_rect(stage);
            self.home_hero.ui(&mut child, Vec2::new(HERO.2, HERO.3));
        }
        let play = self.hit(ui, "play", rect(283., 539.4, 400., 85.6), home, !busy);
        if play.down {
            self.down = Some("play");
        }
        ids.push(("play", !busy));
        let tr = trouble.is_some() && home;
        let fix = tr && trouble.as_ref().is_some_and(|t| t.action != "-");
        let t_fix = self.hit(ui, "t_fix", rect(227., 478., 250., 38.), fix, true);
        let t_report = self.hit(ui, "t_report", rect(if fix { 489. } else { 358. }, 478., 250., 38.), tr, true);
        let t_close = self.hit(ui, "t_close", rect(735., 366., 24., 24.), tr, true);
        for (i, id) in SRV.into_iter().enumerate() {
            if self.hit(ui, id, rect(873., 126. + 172. * i as f32, 286., 160.), i < modes.len(), true).click {
                self.settings.mode = modes[i].id.clone();
                self.save();
                self.page = "home";
                self.advanced = false;
            }
            ids.push((id, true));
        }
        if !ctx.input(|i| i.pointer.any_down()) {
            self.down = None;
        }
        self.animate(&ctx, dt, &ids);
        if play.click {
            self.play();
        }
        if t_fix.click {
            let t = self.run.trouble.lock().unwrap().take();
            if t.is_some_and(|t| t.action == "settings") {
                self.page = "settings";
                self.advanced = false;
            } else {
                self.repair();
            }
        }
        if t_report.click {
            self.report();
        }
        if t_close.click {
            *self.run.trouble.lock().unwrap() = None;
        }

        // ---- навигация
        fill(p, 5., 59., 104., 600., veil());
        let names = ["Главная", "Профиль", "Настройки"];
        let ics: [(&'static str, &'static [u8]); 3] = [("ic_home", IC_HOME), ("ic_profile", IC_PROFILE), ("ic_settings", IC_SETTINGS)];
        for i in 0..3 {
            let id = ["nav_home", "nav_profile", "nav_settings"][i];
            let y = 73. + 110. * i as f32;
            let a = self.an(id)[0];
            if a > 0. {
                let t = self.tex.img(&ctx, "nav_on", NAV_ON, 90., 96.);
                image(p, t, rect(13., y - 2., 90., 96.), Color32::from_white_alpha((a.min(1.) * 255.) as u8));
            }
            let t = self.tex.img(&ctx, ics[i].0, ics[i].1, 44., 44.);
            image(p, t, rect(36., y + 12., 44., 44.), WHITE);
            let on = ["home", "profile", "settings"][i] == self.page || self.hov(id);
            center(p, names[i], f(15.), if on { WHITE } else { hex(0xc4d2f0) }, 13., 90., y + 64.);
        }

        // ---- сцена
        for (x, y, w, h) in [(109., 59., 748., 2.), (109., 651., 748., 2.), (109., 61., 2., 590.), (855., 61., 2., 590.)] {
            fill(p, x, y, w, h, hex(0x366bcb));
        }
        let sp = p.with_clip_rect(stage);
        if home {
            self.draw_home_overlay(&sp, &ctx, trouble.as_ref(), [t_fix, t_report, t_close], busy);
        } else {
            fill(&sp, 111., 61., 744., 590., Color32::from_black_alpha(107));
            let panel = self.tex.get(&ctx, "panel:672x534", |t, s| to_color(&nine(t.src("panel", PANEL), 52., 26., 672., 534., s)));
            image(&sp, panel, rect(147., 89., 672., 534.), WHITE);
            if self.page == "profile" {
                self.draw_profile(ui, &sp, busy);
            } else {
                self.draw_settings(ui, &sp, busy);
            }
        }
        fill(p, 109., 653., 748., 6., veil());

        // ---- режимы
        fill(p, 857., 59., 318., 600., veil());
        text(p, "Режимы", b(30.), WHITE, 873., 78.);
        for (i, md) in modes.iter().enumerate().take(3) {
            let on = chosen.as_ref().is_some_and(|c| c.id == md.id);
            self.server_card(&ctx, p, md, on, 873., 126. + 172. * i as f32, self.an(SRV[i])[0]);
        }
    }

    fn draw_home_overlay(&mut self, p: &Painter, ctx: &egui::Context, t: Option<&crate::trouble::Trouble>, b3: [Hit; 3], busy: bool) {
        let st = self.status_text();
        if let Some(t) = t {
            boxed(p, 203., 358., 560., 172., 4., 3., hex(0xb07a3a), rgba(0x060e32, 0.96));
            center(p, &t.title, b(19.), WARN, 203., 560., 376.);
            let mut y = 406.;
            for l in wrap(p, &t.text, f(14.), 500.) {
                center(p, &l, f(14.), TEXT, 203., 560., y);
                y += 20.;
            }
            let fix = t.action != "-";
            for (i, h) in b3[..2].iter().enumerate() {
                if i == 0 && !fix {
                    continue;
                }
                let x = if i == 0 || !fix { if i == 0 { 227. } else { 358. } } else { 489. };
                let r = rect(x, 478., 250., 38.);
                boxed(p, r.min.x, r.min.y, 250., 38., 4., 2., if h.hover { ACCENT } else { hex(0x4575cc) }, if h.hover { hex(0x1d4089) } else { hex(0x152b66) });
                let l = if i == 1 { "Собрать отчёт" } else if t.action == "settings" { "Открыть настройки" } else { "Проверить файлы" };
                center(p, l, f(15.), WHITE, r.min.x, 250., r.min.y + 10.);
            }
            let c = if b3[2].hover { WHITE } else { hex(0x96ace2) };
            for k in 0..6 {
                let k = k as f32;
                fill(p, 735. + 6. + k * 2., 366. + 6. + k * 2., 2., 2., c);
                fill(p, 735. + 16. - k * 2., 366. + 6. + k * 2., 2., 2., c);
            }
        } else if !st.is_empty() {
            let warn = st.starts_with("Ошибка");
            boxed(p, 203., 491., 560., 36., 4., 3., EDGE_DIM, rgba(0x060e32, 0.92));
            let (done, total) = {
                let g = self.run.prog.lock().unwrap();
                (g.done, g.total)
            };
            let frac = if busy && total > 0 { (done as f32 / total as f32).min(1.) } else { 0. };
            if frac > 0. {
                fill(p, 208., 496., (frac * 560. - 10.).max(0.), 26., SEL);
            }
            let sh = ellipsis(p, &st, f(15.), 536.);
            center(p, &sh, f(15.), if warn { WARN } else { TEXT }, 203., 560., 509. - 7.5);
        }
        self.play_button(ctx, p, "play", rect(283., 539.4, 400., 85.6), busy, 0.08);
    }

    /// Кнопка-картинка play.png: при наведении растёт (1.08 / 1.06) и светлеет; надпись — пиксельными буквами.
    fn play_button(&mut self, ctx: &egui::Context, p: &Painter, id: &'static str, r: Rect, busy: bool, grow: f32) {
        let [a, bb] = self.an(id);
        let k = if busy { 1. } else { 1. + grow * a };
        let c = r.center();
        let sr = Rect::from_center_size(c, r.size() * k);
        let (w, h) = (r.width(), r.height());
        let key = format!("play:{w}x{h}");
        let base = self.tex.get(ctx, &key, |t, s| to_color(&scaled(t.src("play", PLAY), (w * s).round() as u32, (h * s).round() as u32)));
        if busy {
            let dim = self.tex.get(ctx, &format!("{key}:busy"), |t, s| {
                to_color(&filter(&scaled(t.src("play", PLAY), (w * s).round() as u32, (h * s).round() as u32), 0.9, 0.45))
            });
            image(p, dim, sr, WHITE);
        } else {
            image(p, base, sr, WHITE);
            if bb > 0. {
                let br = self.tex.get(ctx, &format!("{key}:bright"), |t, s| {
                    to_color(&filter(&scaled(t.src("play", PLAY), (w * s).round() as u32, (h * s).round() as u32), 1.06, 1.))
                });
                image(p, br, sr, Color32::from_white_alpha((bb.min(1.) * 255.) as u8));
            }
        }
        let shadow = rgba(0x081442, 0.25);
        let (x, y) = (r.min.x, r.min.y);
        if id == "play" {
            if busy {
                center(p, "Подготовка…", f(30.), INK, x, w, y + (h - 2.16 - 30.) / 2.);
            } else {
                mc_word(p, "ИГРАТЬ", 5., INK, shadow, x + 97.5, y + 23.3, k, c);
            }
        } else if self.asking.is_some() {
            center(p, "Проверяем…", f(22.), INK, x, w, y + (h - 2.16 - 22.) / 2.);
        } else if id == "r_go" && self.changing {
            mc_word(p, "СОХРАНИТЬ", 3., INK, shadow, x + 57., y + 20.5, k, c);
        } else if id == "a_go" {
            mc_word(p, "ВОЙТИ", 4., INK, shadow, x + 82., y + 17.2, k, c);
        } else {
            mc_word(p, "ЗАРЕГИСТРИРОВАТЬСЯ", 2., INK, shadow, x + 25., y + 24.1, k, c);
        }
    }

    /// Карточка режима: рамка-градиент, картинка (не выбранный — приглушённая), затемнение снизу, подпись, онлайн.
    #[allow(clippy::too_many_arguments)]
    fn server_card(&mut self, ctx: &egui::Context, p: &Painter, md: &crate::modes::Mode, on: bool, x: f32, y: f32, a: f32) {
        let (w, h) = (286., 160.);
        let key = format!("card:{}:{on}", md.image);
        let make = |t: &mut Tex, s: f32, bright: bool| {
            let mut c = Px::new(w, h, s);
            let (light, dark) = if on { (hex(0xddfaff), hex(0x54baff)) } else { (hex(0x649ded), hex(0x3453a0)) };
            c.fill(&in_step(0., 0., w, h, 5.), &linear(150., 0., 0., w, h, vec![(0., light), (0.58, dark), (1., light)]), 1);
            let fs = 4.;
            let inner = in_step(fs, fs, w - 2. * fs, h - 2. * fs, 5.);
            let (name, src) = match md.image.as_str() {
                "nebula" => ("srv_nebula", SRV_NEBULA),
                "outpost" => ("srv_outpost", SRV_OUTPOST),
                _ => ("srv_odyssey", SRV_ODYSSEY),
            };
            let img = t.src(name, src).clone();
            let img = if on { img } else { filter(&scaled(&img, img.width() / 2, img.height() / 2), 0.77, 0.62) };
            c.cover(&img, fs, fs, w - 2. * fs, h - 2. * fs, 0.5, 0.42, &inner);
            let g = linear(180., fs, fs, w - 2. * fs, h - 2. * fs, vec![(0., rgba(0x070d2c, 0.06)), (0.2, rgba(0x070d2c, 0.06)), (1., rgba(0x070d2c, 0.96))]);
            c.fill(&inner, &g, 1);
            let im = c.rgba();
            to_color(&if bright { filter(&im, 1.14, 1.) } else { im })
        };
        let base = self.tex.get(ctx, &key, |t, s| make(t, s, false));
        image(p, base, rect(x, y, w, h), WHITE);
        if a > 0. {
            let br = self.tex.get(ctx, &format!("{key}:bright"), |t, s| make(t, s, true));
            image(p, br, rect(x, y, w, h), Color32::from_white_alpha((a.min(1.) * 255.) as u8));
        }
        let mut size = 20.;
        while size > 14. && width(p, &md.name, b(size)) > w - 30. {
            size -= 1.; // длинное имя — мельче, а не обрезать
        }
        text(p, &md.name, b(size), NAVY, x + 17., y + 92.);
        text(p, &md.name, b(size), WHITE, x + 15., y + 90.);
        let d = ellipsis(p, &md.desc, f(13.), w - 30.);
        text(p, &d, f(13.), hex(0xc9d9fb), x + 15., y + 115.);
        let up = md.online.is_some();
        fill(p, x + 15., y + 137., 8., 8., if up { hex(0x58d86a) } else { hex(0x6f7fae) });
        let o = md.online.map_or("Нет данных".to_string(), |n| format!("В игре: {n}"));
        text(p, &o, f(13.), if up { hex(0xbff3c8) } else { MUTED }, x + 29., y + 134.);
        let st = if on { "Выбрано" } else { "Выбрать" };
        let sw = width(p, st, f(13.));
        text(p, st, f(13.), if on { hex(0x9ce7ff) } else { hex(0xbed6ff) }, x + w - 15. - sw, y + 134.);
    }

    // ---- профиль

    fn sm(&self, p: &Painter, id: &str, r: Rect, label: &str, e: Color32, fl: Color32, fh: Color32, on: bool) {
        boxed(p, r.min.x, r.min.y, r.width(), r.height(), 2., 2., e, if self.hov(id) && on { fh } else { fl });
        text(p, label, f(14.), TEXT, r.min.x + 8., r.min.y + 7.);
    }

    fn draw_profile(&mut self, ui: &mut egui::Ui, p: &Painter, busy: bool) {
        let ctx = ui.ctx().clone();
        let own = self.skin_name.is_some();
        let (p1, p2) = (354., 413. + if own { 30. } else { 0. });
        let lo = self.hit(ui, "logout", rect(421., 252., 174.7, 29.), true, true);
        let pw = self.hit(ui, "passwd", rect(604., 252., 148., 29.), true, true);
        let acts = |top: f32, own: bool| -> (Rect, Option<Rect>) {
            let (pick, clear, y) = (90.7, 72., top + 15.5);
            if own {
                (rect(769. - clear - 6. - pick, y, pick, 29.), Some(rect(769. - clear, y, clear, 29.)))
            } else {
                (rect(769. - pick, y, pick, 29.), None)
            }
        };
        let (sk_pick, sk_clear) = acts(p1, own);
        let (cp_pick, cp_clear) = acts(p2, self.cape_name.is_some());
        let h_skp = self.hit(ui, "skin_pick", sk_pick, true, !busy);
        let h_skc = self.hit(ui, "skin_clear", sk_clear.unwrap_or(Rect::NOTHING), sk_clear.is_some(), !busy);
        let h_cpp = self.hit(ui, "cape_pick", cp_pick, true, !busy);
        let h_cpc = self.hit(ui, "cape_clear", cp_clear.unwrap_or(Rect::NOTHING), cp_clear.is_some(), !busy);
        let h_slim = self.hit(ui, "slim", rect(421., 413., 348., 30.), own, !busy);

        text(p, "Профиль", b(30.), WHITE, 181., 120.);
        // витрина: рамка-градиент, свет на фоне, подставка
        let show = self.tex.get(&ctx, "showcase", |_, s| {
            let (x0, y0, w, h) = (181., 170., 208., 423.);
            let mut c = Px::new(w, h, s);
            let g = linear(155., 0., 0., w, h, vec![(0., hex(0x81c7ff)), (0.58, hex(0x2e50ba)), (1., hex(0x4276dc))]);
            c.fill(&in_step(0., 0., w, h, 4.), &g, 1);
            let inner = in_step(3., 3., w - 6., h - 6., 4.);
            c.fill(&inner, &linear(180., 3., 3., w - 6., h - 6., vec![(0., hex(0x101f5c)), (1., hex(0x080f34))]), 1);
            c.fill(&inner, &radial(3., 3., w - 6., h - 6., 0.5, 0.34, vec![(0., hex(0x2555b2)), (0.66, rgba(0x2555b2, 0.))]), 1);
            // подставка
            let (px, py, pw, ph) = (197. - x0, 543. - y0, 176., 32.);
            let ped = move |x: f32, y: f32| {
                if x < px || x > px + pw || y < py || y > py + ph {
                    return false;
                }
                if y < py + 20. {
                    let k = (y - py) / 20. * 18.;
                    return x >= px + 18. - k && x <= px + pw - 18. + k;
                }
                true
            };
            let pg = move |_: f32, y: f32| {
                let t = (y - py) / ph;
                c4(if t < 2. / 32. {
                    hex(0x4a87e2)
                } else if t < 24. / 32. {
                    let u = (t - 2. / 32.) / (22. / 32.);
                    let (a, b2) = (hex(0x1a3984), hex(0x111e50));
                    Color32::from_rgb(
                        (a.r() as f32 + (b2.r() as f32 - a.r() as f32) * u) as u8,
                        (a.g() as f32 + (b2.g() as f32 - a.g() as f32) * u) as u8,
                        (a.b() as f32 + (b2.b() as f32 - a.b() as f32) * u) as u8,
                    )
                } else {
                    hex(0x284b9c)
                })
            };
            c.fill(&ped, &pg, 4);
            c.image()
        });
        image(p, show, rect(181., 170., 208., 423.), WHITE);
        let mut child = ui.new_child(egui::UiBuilder::new().max_rect(rect(181., 182., 208., 377.)));
        child.set_clip_rect(rect(184., 173., 202., 417.));
        self.prof_hero.ui(&mut child, Vec2::new(208., 377.));

        // аккаунт
        boxed(p, 405., 170., 380., 126., 4., 2., hex(0x304fa6), hex(0x101f52));
        text(p, "Аккаунт", b(19.), ACCENT, 421., 186.);
        text(p, "Ник", f(16.), MUTED, 421., 222.);
        let nick = self.session.as_ref().map(|s| s.nick.clone()).unwrap_or_else(|| self.settings.nick.clone());
        let n = ellipsis(p, &nick, b(21.), 300.);
        text(p, &n, b(21.), WHITE, 463., 217.);
        let (e1, f1, f1h) = (hex(0x435b9c), hex(0x132352), hex(0x263a75));
        self.sm(p, "logout", rect(421., 252., 174.7, 29.), "Выйти из аккаунта", e1, f1, f1h, true);
        self.sm(p, "passwd", rect(604., 252., 148., 29.), "Сменить пароль", e1, f1, f1h, true);

        // внешний вид
        let ah = 168. + if own { 30. } else { 0. };
        boxed(p, 405., 308., 380., ah, 4., 2., hex(0x304fa6), hex(0x101f52));
        text(p, "Внешний вид", b(19.), ACCENT, 421., 324.);
        let (e2, f2, f2h) = (EDGE_DIM, hex(0x142c78), hex(0x1e42aa));
        for (top, name, val, none, pick, clear, pid, cid) in [
            (p1, "Скин", self.skin_name.clone(), "Стандартный", sk_pick, sk_clear, "skin_pick", "skin_clear"),
            (p2, "Плащ", self.cape_name.clone(), "Не выбран", cp_pick, cp_clear, "cape_pick", "cape_clear"),
        ] {
            fill(p, 421., top, 348., 1., hex(0x2c4488));
            text(p, name, f(16.), TEXT, 421., top + 12.);
            let v = ellipsis(p, val.as_deref().unwrap_or(none), f(14.), 249.);
            text(p, &v, f(14.), if val.is_some() { OK } else { MUTED }, 421., top + 33.);
            self.sm(p, pid, pick, "Выбрать…", e2, f2, f2h, !busy);
            if let Some(c) = clear {
                self.sm(p, cid, c, "Убрать", e2, f2, f2h, !busy);
            }
        }
        if own {
            checkbox(p, 425., 418., self.slim);
            text(p, "Тонкие руки", f(14.), hex(0xc9d9fb), 449., 417.5);
        }
        if !self.prof_msg.is_empty() {
            let mut y = 308. + ah + 12.;
            for l in wrap(p, &self.prof_msg, f(13.), 372.) {
                text(p, &l, f(13.), if self.prof_ok { OK } else { WARN }, 409., y);
                y += 13. * 1.0898;
            }
        }

        if lo.click {
            self.do_logout();
        }
        if pw.click {
            self.show_change();
        }
        if h_skp.click {
            self.pick_skin(false);
        }
        if h_cpp.click {
            self.pick_skin(true);
        }
        if h_skc.click || h_cpc.click {
            crate::skin::clear(&self.game, h_cpc.click);
            self.reload_skin();
        }
        if h_slim.click {
            self.slim = !self.slim;
            let _ = crate::skin::set_slim(&self.game, self.slim);
            self.reload_skin();
        }
    }

    // ---- настройки

    fn link(&self, p: &Painter, id: &str, s: &str, x: f32, top: f32, size: f32) {
        let c = if self.hov(id) { WHITE } else { ACCENT };
        let w = text(p, s, f(size), c, x, top);
        fill(p, x, (top + size * 0.888888 + 2.).round(), w, 1., c);
    }

    fn choice(&self, p: &Painter, id: &str, r: Rect, strong: &str, small: &str, on: bool, en: bool) {
        p.rect_filled(r, 0., if on { hex(0x183474) } else { hex(0x0c1742) });
        let e = if on {
            hex(0x6faaff)
        } else if self.hov(id) && en {
            hex(0x547fd7)
        } else {
            hex(0x2c4488)
        };
        p.rect_stroke(r, 0., egui::Stroke::new(1_f32, e), egui::StrokeKind::Inside);
        radio(p, r.min.x + 11., r.min.y + 18., on);
        text(p, strong, b(16.), TEXT, r.min.x + 34., r.min.y + 8.);
        text(p, small, f(13.), hex(0xb7c9f3), r.min.x + 34., r.min.y + 27.);
    }

    fn draw_settings(&mut self, ui: &mut egui::Ui, p: &Painter, busy: bool) {
        let adv = self.advanced;
        let link_w = width(p, if adv { "Назад" } else { "Дополнительно" }, f(15.));
        let ad_y = if adv { 352. } else { 588. };
        let h_adv = self.hit(ui, "adv", rect(181., ad_y, link_w, 20.), true, true);
        if adv {
            let zgc = self.hit(ui, "zgc", rect(197., 216., 264., 49.), true, !busy);
            let g1 = self.hit(ui, "g1", rect(197., 273., 264., 49.), true, !busy);
            // «Авто» справа от заголовка: сборщик по компьютеру (settings.rs Machine)
            let gc_auto = self.settings.gc_auto;
            let aw = width(p, "Авто", f(15.));
            let h_gca = self.hit(ui, "gc_auto", rect(461. - aw, 188., aw, 20.), true, !busy && !gc_auto);
            text(p, "Дополнительно", b(30.), WHITE, 181., 120.);
            boxed(p, 181., 170., 296., 167., 4., 2., hex(0x304fa6), hex(0x101f52));
            text(p, "Сборщик", b(19.), ACCENT, 197., 186.);
            if gc_auto {
                text(p, "Авто", f(15.), MUTED, 461. - aw, 188.);
            } else {
                self.link(p, "gc_auto", "Авто", 461. - aw, 188., 15.);
            }
            let is_g1 = self.settings.gc_on(&crate::settings::Machine::get()) == "g1";
            self.choice(p, "zgc", rect(197., 216., 264., 49.), "ZGC", "Ровнее", !is_g1, !busy);
            self.choice(p, "g1", rect(197., 273., 264., 49.), "G1", "Выше средний FPS", is_g1, !busy);
            // AOT-кэш классов Java (aot.rs): по умолчанию выключен; строится фоном после закрытия игры
            let h_aot = self.hit(ui, "aot", rect(489., 170., 296., 167.), true, !busy);
            boxed(p, 489., 170., 296., 167., 4., 2., if h_aot.hover && !busy { hex(0x547fd7) } else { hex(0x304fa6) }, hex(0x101f52));
            text(p, "Быстрая загрузка", b(19.), ACCENT, 505., 186.);
            checkbox(p, 505., 224., self.settings.aot_cache);
            text(p, "Кэш классов Java", b(16.), TEXT, 528., 213.);
            let why = crate::play::aot_text(&self.settings, &self.paths, is_g1);
            text(p, why, f(13.), hex(0xb7c9f3), 528., 233.);
            for (i, l) in ["Игра грузится быстрее.", "Первый раз — несколько минут", "фоном после закрытия игры."].iter().enumerate() {
                text(p, l, f(13.), MUTED, 505., 262. + i as f32 * 17.);
            }
            if h_aot.click {
                self.settings.aot_cache = !self.settings.aot_cache;
                self.save();
                if !self.settings.aot_cache {
                    crate::aot::clear(&self.paths);
                }
            }
            self.link(p, "adv", "Назад", 181., ad_y, 15.);
            // журнал лаунчера — последние 40 строк
            let log = {
                let g = self.run.prog.lock().unwrap();
                g.log[g.log.len().saturating_sub(40)..].join("\n")
            };
            if !log.is_empty() {
                let r = rect(181., 466., 604., 128.);
                let mut child = ui.new_child(egui::UiBuilder::new().max_rect(r));
                child.set_clip_rect(r);
                egui::ScrollArea::vertical().stick_to_bottom(true).max_height(128.).show(&mut child, |ui| {
                    ui.set_width(596.);
                    ui.add(egui::Label::new(egui::RichText::new(log).font(f(12.)).color(MUTED)).wrap());
                });
            }
            for (h, gc) in [(zgc, "zgc"), (g1, "g1")] {
                if h.click && (self.settings.gc_auto || self.settings.gc != gc) {
                    self.settings.gc = gc.into();
                    self.settings.gc_auto = false;
                    self.save();
                }
            }
            if h_gca.click && !gc_auto {
                self.settings.gc_auto = true;
                self.save();
            }
            if h_adv.click {
                self.advanced = false;
            }
            return;
        }
        let ram = self.hit(ui, "ram", rect(197., 216., 572., 24.), true, !busy);
        let auto = self.hit(ui, "auto", rect(181., 284., 604., 54.), true, !busy);
        let folder = self.hit(ui, "folder", rect(181., 350., 296., 46.), true, true);
        let rep = self.hit(ui, "repair", rect(489., 350., 296., 46.), true, !busy);
        // «Авто» после заголовка «Память»: память по компьютеру (settings.rs Machine); ползунок — свой выбор
        let mem_auto = self.settings.mem_auto;
        let ax = 197. + width(p, "Память", b(19.)) + 14.;
        let aw = width(p, "Авто", f(15.));
        let h_mema = self.hit(ui, "mem_auto", rect(ax, 188., aw, 20.), true, !busy && !mem_auto);
        if let Some(x) = ram.drag {
            let k = ((x - 197. - 8.) / (572. - 16.)).clamp(0., 1.);
            let v = crate::settings::mem_fix(1024 + (k * 14.).round() as u32 * 512);
            if v != self.settings.mem_mb || self.settings.mem_auto {
                self.settings.mem_mb = v;
                self.settings.mem_auto = false;
                self.save();
            }
        }
        if h_mema.click && !mem_auto {
            self.settings.mem_auto = true;
            self.save();
        }
        let mem = self.settings.mem_on(&crate::settings::Machine::get());
        text(p, "Настройки", b(30.), WHITE, 181., 120.);
        boxed(p, 181., 170., 604., 102., 4., 2., hex(0x304fa6), hex(0x101f52));
        text(p, "Память", b(19.), ACCENT, 197., 186.);
        if self.settings.mem_auto {
            text(p, "Авто", f(15.), MUTED, ax, 188.);
        } else {
            self.link(p, "mem_auto", "Авто", ax, 188., 15.);
        }
        let rv = format!("{mem} МБ");
        let rw = width(p, &rv, b(19.));
        text(p, &rv, b(19.), WHITE, 769. - rw, 186.);
        let k = (mem as f32 - 1024.) / 7168.;
        let (mut c1, mut c2, mut th, mut ts) = (hex(0x72ccff), hex(0x253f80), hex(0xd3f3ff), hex(0x68b7ef));
        if busy {
            // :disabled → filter: saturate(.5)
            (c1, c2, th, ts) = (sat(c1, 0.5), sat(c2, 0.5), sat(th, 0.5), sat(ts, 0.5));
        }
        fill(p, 197., 224., 572., 8., c2);
        fill(p, 197., 224., 572. * k, 8., c1);
        let tx = (197. + k * (572. - 16.)).round();
        fill(p, tx, 220., 16., 16., th);
        fill(p, tx, 233., 16., 3., ts);
        text(p, "1 ГБ", f(13.), MUTED, 197., 243.);
        let w8 = width(p, "8 ГБ", f(13.));
        text(p, "8 ГБ", f(13.), MUTED, 769. - w8, 243.);

        boxed(p, 181., 284., 604., 54., 4., 2., if auto.hover && !busy { hex(0x547fd7) } else { hex(0x304fa6) }, hex(0x101f52));
        checkbox(p, 197., 304., self.settings.auto);
        text(p, "Автонастройка качества", b(16.), TEXT, 220., 293.);
        let sub = crate::play::auto_text(self.settings.auto, self.auto_level.as_deref());
        text(p, &sub, f(13.), hex(0xb7c9f3), 220., 313.);
        for (h, x, en) in [(folder, 181., true), (rep, 489., !busy)] {
            let hv = h.hover && en;
            boxed(p, x, 350., 296., 46., 4., 2., if hv { ACCENT } else { hex(0x4575cc) }, if hv { hex(0x1d4089) } else { hex(0x152b66) });
        }
        // значок папки
        let (ix, iy) = (181. + 85., 350. + 15.);
        fill(p, ix, iy, 8., 4., hex(0x88d9ff));
        fill(p, ix, iy + 4., 18., 2., hex(0x88d9ff));
        fill(p, ix, iy + 6., 20., 10., hex(0x5fb3f3));
        text(p, "Папка игры", f(16.), hex(0xe2efff), 181. + 115., 350. + 14.5);
        center(p, "Проверить файлы", f(16.), if !busy { hex(0xe2efff) } else { MUTED }, 489., 296., 350. + 14.5);
        // эффекты (docs/PORT26-RENDER.md R5): профиль пишется в game/honoka-perf.json, действует со следующего запуска игры
        {
            use crate::effects::Profile as Fx;
            let fx = crate::effects::current(&self.game);
            boxed(p, 181., 408., 604., 168., 4., 2., hex(0x304fa6), hex(0x101f52));
            text(p, "Эффекты", b(19.), ACCENT, 197., 424.);
            let note = "со следующего запуска игры";
            let nw = width(p, note, f(13.));
            text(p, note, f(13.), MUTED, 769. - nw, 428.);
            let rows: [(&'static str, Fx, &str, &str); 4] = [
                ("fx_orig", Fx::Original, "Исходный", "Всё как задумано"),
                ("fx_bal", Fx::Balanced, "Баланс", "Меньше частиц окружения"),
                ("fx_low", Fx::Low, "Слабый ПК", "Без погоды и мелких частиц"),
                ("fx_own", Fx::Custom, "Свой", "Правка honoka-perf.json"),
            ];
            for (i, (id, prof, t1, t2)) in rows.into_iter().enumerate() {
                let r = rect(197. + (i % 2) as f32 * 290., 454. + (i / 2) as f32 * 57., 282., 49.);
                let en = !busy && prof != Fx::Custom;
                let h = self.hit(ui, id, r, true, en);
                self.choice(p, id, r, t1, t2, fx == prof, en);
                if h.click && fx != prof {
                    let _ = crate::effects::set(&self.game, prof);
                }
            }
        }
        self.link(p, "adv", "Дополнительно", 181., ad_y, 15.);
        let hint = "Игра не запускается — нажми «Проверить файлы»";
        let hw = width(p, hint, f(13.));
        text(p, hint, f(13.), MUTED, 785. - hw, ad_y + 1.);

        if auto.click {
            self.settings.auto = !self.settings.auto;
            self.save();
            // включили заново — подбор с чистого листа
            if self.settings.auto && !self.shot {
                let _ = crate::settings::Settings::fresh(&self.paths);
            }
        }
        if folder.click {
            super::open(&self.game);
        }
        if rep.click {
            self.page = "home";
            self.repair();
        }
        if h_adv.click {
            self.advanced = true;
        }
    }

    // ---------------------------------------------------------------- вход и регистрация

    fn msg_h(p: &Painter, s: &str, w: f32) -> f32 {
        (wrap(p, s, f(13.), w).len() as f32 * 13. * 1.0898).max(16.)
    }

    /// Панель формы с тенью drop-shadow(0 14px 28px rgba(2,5,23,.6)).
    fn auth_panel(&mut self, ctx: &egui::Context, p: &Painter, x: f32, y: f32, w: f32, h: f32) {
        let pad = 60.;
        let sh = self.tex.get(ctx, &format!("panel-shadow:{w}x{h}"), |t, s| {
            let pn = nine(t.src("panel", PANEL), 52., 26., w, h, s);
            to_color(&shadow(&pn, 28. * s, rgba(0x020517, 0.6), (pad * s).ceil() as u32))
        });
        image(p, sh, rect(x - pad, y + 14. - pad, w + 2. * pad, h + 2. * pad), WHITE);
        let pn = self.tex.get(ctx, &format!("panel:{w}x{h}"), |t, s| to_color(&nine(t.src("panel", PANEL), 52., 26., w, h, s)));
        image(p, pn, rect(x, y, w, h), WHITE);
    }

    /// Логотип с голубым свечением drop-shadow(0 0 14px rgba(58,128,255,.6)).
    fn glow_logo(&mut self, ctx: &egui::Context, p: &Painter, x: f32, y: f32, size: f32) {
        let pad = 30.;
        let sh = self.tex.get(ctx, &format!("logo-glow:{size}"), |t, s| {
            let l = scaled(t.src("logo", LOGO), (size * s).round() as u32, (size * s).round() as u32);
            to_color(&shadow(&l, 14. * s, rgba(0x3a80ff, 0.6), (pad * s).ceil() as u32))
        });
        image(p, sh, rect(x - pad, y - pad, size + 2. * pad, size + 2. * pad), WHITE);
        let l = self.tex.img(ctx, "logo", LOGO, size, size);
        image(p, l, rect(x, y, size, size), WHITE);
    }

    fn draw_auth(&mut self, ui: &mut egui::Ui, p: &Painter, dt: f32) {
        let ctx = ui.ctx().clone();
        let vig = self.tex.get(&ctx, "auth-bg", |_, s| {
            let mut c = Px::new(1170., 600., s);
            let g = radial(0., 0., 1170., 600., 0.5, 0.43, vec![(0., rgba(0x0c2373, 0.12)), (1., rgba(0x040922, 0.66))]);
            c.fill(&|_, _| true, &g, 1);
            c.image()
        });
        image(p, vig, rect(5., 59., 1170., 600.), WHITE);
        let asking = self.asking.is_some();
        let reg = self.screen == Screen::Register;
        let focus = self.focus.take();
        if !reg {
            let d = if self.a_msg.is_empty() { 0. } else { Self::msg_h(p, &self.a_msg, 328.) + 14. };
            let h = AUTH_BASE + d;
            let y = 75. + (568. - h) / 2.;
            let by = y.round();
            let fw = width(p, "Забыть", f(14.));
            let forget = self.hit(ui, "a_forget", rect(754. - fw, y + 239., fw, 18.), self.a_hint && !asking, true);
            let go = self.hit(ui, "a_go", rect(440., y + 318. + d, 300., 64.2), true, !asking);
            if go.down {
                self.down = Some("a_go");
            }
            let regl = self.hit(ui, "a_register", rect(563.7, y + 414.2 + d, 183.3, 19.), true, !asking);
            if !ctx.input(|i| i.pointer.any_down()) {
                self.down = None;
            }
            self.animate(&ctx, dt, &[("a_go", !asking)]);
            self.auth_panel(&ctx, p, 384., by, 412., h.round());
            self.glow_logo(&ctx, p, 557., by + 35., 66.);
            center(p, "Вход в Cadance", f(29.), WHITE, 426., 328., by + 113.);
            text(p, "Ник", f(15.), hex(0xc9d9fb), 426., by + 162.);
            text(p, "Пароль", f(15.), hex(0xc9d9fb), 426., by + 240.);
            if self.a_hint && !asking {
                self.link(p, "a_forget", "Забыть", 754. - fw, by + 240., 14.);
            }
            let hint = if self.a_hint { "Пароль запомнен" } else { "" };
            let nick_before = self.a_nick.clone();
            let rn = field(ui, "a_nick", &mut self.a_nick, rect(426., (y + 184.).round(), 328., 42.), 9, false, "", !asking, 16);
            let rp = field(ui, "a_pass", &mut self.a_pass, rect(426., (y + 262.).round(), 328., 42.), 9, true, hint, !asking, usize::MAX);
            match focus {
                Some(Field::ANick) => rn.request_focus(),
                Some(Field::APass) => rp.request_focus(),
                _ => {}
            }
            if self.a_nick != nick_before {
                self.nick_typed();
            }
            if !self.a_msg.is_empty() {
                let mut ty = by + 318.;
                for l in wrap(p, &self.a_msg, f(13.), 328.) {
                    center(p, &l, f(13.), WARN, 426., 328., ty + (13. * 1.0898 - 13.) / 2.);
                    ty += 13. * 1.0898;
                }
            }
            self.play_button(&ctx, p, "a_go", rect(440., y + 318. + d, 300., 64.2), asking, 0.06);
            fill(p, 426., (by + 398.2 + d).round(), 328., 1., rgba(0x8adeff, 0.24));
            text(p, "Нет аккаунта?", f(14.), hex(0xc9d9fb), 433., by + 416.2 + d);
            self.link(p, "a_register", "Зарегистрироваться!", 566.7, by + 416.2 + d, 14.);
            let enter = ctx.input(|i| i.key_pressed(Key::Enter)) && (rn.lost_focus() || rp.lost_focus());
            if go.click || enter {
                self.do_login();
            }
            if forget.click {
                self.forget();
            }
            if regl.click {
                self.show_registration(true);
            }
            return;
        }
        let ch = self.changing;
        let d = if self.r_msg.is_empty() { 0. } else { Self::msg_h(p, &self.r_msg, 356.) + 10. };
        let h = REG_BASE + d;
        let y = 75. + (568. - h) / 2.;
        let by = y.round();
        let go = self.hit(ui, "r_go", rect(440., y + 309. + d, 300., 64.2), true, !asking);
        if go.down {
            self.down = Some("r_go");
        }
        let back = self.hit(ui, "r_back", rect(if ch { 564. } else { 647.7 }, y + 396.2 + d, 52.7, 19.), true, !asking);
        if !ctx.input(|i| i.pointer.any_down()) {
            self.down = None;
        }
        self.animate(&ctx, dt, &[("r_go", !asking)]);
        self.auth_panel(&ctx, p, 370., by, 440., h.round());
        self.glow_logo(&ctx, p, 413., by + 35., 52.);
        text(p, if ch { "Сменить пароль" } else { "Создать аккаунт" }, f(29.), WHITE, 477., by + 46.);
        let ls = if ch { ["Старый пароль", "Новый пароль", "Повтори новый пароль"] } else { ["Ник", "Пароль", "Повтори пароль"] };
        for (i, l) in ls.iter().enumerate() {
            text(p, l, f(15.), hex(0xc9d9fb), 412., by + 102. + 69. * i as f32);
        }
        let before = (self.r_nick.clone(), self.r_old.clone(), self.r_pass.clone(), self.r_repeat.clone());
        let fr = |i: f32| rect(412., (y + 123. + 69. * i).round(), 356., 38.);
        let r0 = if ch {
            field(ui, "r_old", &mut self.r_old, fr(0.), 7, true, "", !asking, usize::MAX)
        } else {
            field(ui, "r_nick", &mut self.r_nick, fr(0.), 7, false, "", !asking, 16)
        };
        let r1 = field(ui, "r_pass", &mut self.r_pass, fr(1.), 7, true, "", !asking, usize::MAX);
        let r2 = field(ui, "r_repeat", &mut self.r_repeat, fr(2.), 7, true, "", !asking, usize::MAX);
        match focus {
            Some(Field::RNick) | Some(Field::ROld) => r0.request_focus(),
            Some(Field::RPass) => r1.request_focus(),
            Some(Field::RRepeat) => r2.request_focus(),
            _ => {}
        }
        if before != (self.r_nick.clone(), self.r_old.clone(), self.r_pass.clone(), self.r_repeat.clone()) {
            self.r_msg.clear();
        }
        if !self.r_msg.is_empty() {
            let mut ty = by + 309.;
            for l in wrap(p, &self.r_msg, f(13.), 356.) {
                text(p, &l, f(13.), WARN, 412., ty + (13. * 1.0898 - 13.) / 2.);
                ty += 13. * 1.0898;
            }
        }
        self.play_button(&ctx, p, "r_go", rect(440., y + 309. + d, 300., 64.2), asking, 0.06);
        fill(p, 412., (by + 385.2 + d).round(), 356., 1., rgba(0x8adeff, 0.24));
        if ch {
            let bw = width(p, "Назад", f(14.));
            self.link(p, "r_back", "Назад", 564. + (52.7 - bw) / 2., by + 398.2 + d, 14.);
        } else {
            text(p, "Уже есть аккаунт?", f(14.), hex(0xc9d9fb), 479.7, by + 398.2 + d);
            self.link(p, "r_back", "Войти", 650.7, by + 398.2 + d, 14.);
        }
        let enter = ctx.input(|i| i.key_pressed(Key::Enter)) && (r0.lost_focus() || r1.lost_focus() || r2.lost_focus());
        if go.click || enter {
            self.do_register();
        }
        if back.click {
            self.show_registration(false);
        }
    }
}

