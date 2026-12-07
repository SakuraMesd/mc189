//! Оформление «Cadance»: окно без системной рамки со ступенчатыми углами, слева навигация, в центре космос и
//! кнопка «Играть», справа новости. Запуск игры, вход, профиль и настройки — прежние (App в main.rs).
use crate::{auth, install::Paths, skin, valid_nick, App};
use eframe::egui;
use egui::{pos2, vec2, Align2, Color32, FontId, Painter, Pos2, Rect, Sense};
use std::sync::Arc;

/// Фон космоса (assets/cadance_bg.png, 1280×720) и пиксельный шрифт с кириллицей (тот же, что в интерфейсе игры).
const BG_PNG: &[u8] = include_bytes!("../assets/cadance_bg.png");
const FONT: &[u8] = include_bytes!("../../fonts/rostov.ttf");

const NAVY: Color32 = Color32::from_rgb(7, 13, 44);
const PANEL: Color32 = Color32::from_rgb(10, 24, 78);
const EDGE: Color32 = Color32::from_rgb(58, 128, 255);
const EDGE_DIM: Color32 = Color32::from_rgb(28, 58, 150);
const SEL: Color32 = Color32::from_rgb(24, 72, 226);
const ACCENT: Color32 = Color32::from_rgb(138, 222, 255);
const INK: Color32 = Color32::from_rgb(8, 20, 66);
const WARN: Color32 = Color32::from_rgb(255, 196, 120);
const TOP_H: f32 = 54.0;
const NAV_W: f32 = 104.0;
const NEWS_W: f32 = 318.0;

#[derive(PartialEq, Clone, Copy)]
pub enum Page {
    Home,
    Profile,
    Settings,
}

// Значки — точками, чтобы все были в одном стиле.
const IC_HOME: [&str; 11] = [
    ".....#.....", "....###....", "...#####...", "..#######..", ".#########.", "###########", "..#######..", "..###.###..", "..###.###..", "..###.###..",
    "...........",
];
const IC_USER: [&str; 11] = [
    "....###....", "...#####...", "...#####...", "...#####...", "....###....", "...........", "..#######..", ".#########.", ".#########.", ".#########.",
    "...........",
];
const IC_GEAR: [&str; 11] = [
    "....###....", ".##.###.##.", ".#########.", "..#######..", "####...####", "####...####", "####...####", "..#######..", ".#########.", ".##.###.##.",
    "....###....",
];
const IC_CLOSE: [&str; 7] = ["#.....#", ".#...#.", "..#.#..", "...#...", "..#.#..", ".#...#.", "#.....#"];
const IC_MAX: [&str; 7] = ["#######", "#.....#", "#.....#", "#.....#", "#.....#", "#.....#", "#######"];
const IC_MIN: [&str; 7] = [".......", ".......", ".......", ".......", ".......", ".......", "#######"];
/// Логотип: планета с кольцом (b — синий, g — зелёный, w — кольцо).
const IC_LOGO: [&str; 11] = [
    ".........ww", "...bbbb.ww.", "..bggbbbw..", ".bgggbbwbb.", ".bggbbwbbb.", ".bbbbwbggb.", ".bbbwbbggb.", ".bbwbbbbgb.", "..wbbbbbb..", ".ww.bbbb...",
    "ww.........",
];

/// Прямоугольник со ступенчатыми (пиксельными) углами.
fn stepped(p: &Painter, r: Rect, s: f32, c: Color32) {
    p.rect_filled(Rect::from_min_max(pos2(r.min.x + 2.0 * s, r.min.y), pos2(r.max.x - 2.0 * s, r.max.y)), 0.0, c);
    p.rect_filled(Rect::from_min_max(pos2(r.min.x + s, r.min.y + s), pos2(r.max.x - s, r.max.y - s)), 0.0, c);
    p.rect_filled(Rect::from_min_max(pos2(r.min.x, r.min.y + 2.0 * s), pos2(r.max.x, r.max.y - 2.0 * s)), 0.0, c);
}

/// Ступенчатая рамка с заливкой.
fn stepped_box(p: &Painter, r: Rect, s: f32, edge: Color32, fill: Color32) {
    stepped(p, r, s, edge);
    stepped(p, r.shrink(s.max(2.0)), s, fill);
}

/// Значок из точек: центр, размер точки; цвет по букве.
fn bitmap(p: &Painter, c: Pos2, rows: &[&str], px: f32, col: impl Fn(char) -> Color32) {
    let (w, h) = (rows[0].len() as f32 * px, rows.len() as f32 * px);
    let o = pos2((c.x - w / 2.0).round(), (c.y - h / 2.0).round());
    for (y, row) in rows.iter().enumerate() {
        for (x, ch) in row.chars().enumerate() {
            if ch != '.' {
                p.rect_filled(Rect::from_min_size(pos2(o.x + x as f32 * px, o.y + y as f32 * px), vec2(px, px)), 0.0, col(ch));
            }
        }
    }
}

/// PNG → RGBA8.
fn decode_png(b: &[u8]) -> Option<(usize, usize, Vec<u8>)> {
    let mut d = png::Decoder::new(std::io::Cursor::new(b));
    d.set_transformations(png::Transformations::normalize_to_color8());
    let mut r = d.read_info().ok()?;
    let mut buf = vec![0; r.output_buffer_size()];
    let info = r.next_frame(&mut buf).ok()?;
    buf.truncate(info.buffer_size());
    let (w, h) = (info.width as usize, info.height as usize);
    let px: Vec<u8> = match info.color_type {
        png::ColorType::Rgba => buf,
        png::ColorType::Rgb => buf.chunks_exact(3).flat_map(|c| [c[0], c[1], c[2], 255]).collect(),
        png::ColorType::Grayscale => buf.iter().flat_map(|&g| [g, g, g, 255]).collect(),
        png::ColorType::GrayscaleAlpha => buf.chunks_exact(2).flat_map(|c| [c[0], c[0], c[0], c[1]]).collect(),
        _ => return None,
    };
    (px.len() == w * h * 4).then_some((w, h, px))
}

/// Параметры окна: без системной рамки, прозрачное (углы рисуем сами).
pub fn viewport() -> egui::ViewportBuilder {
    egui::ViewportBuilder::default()
        .with_inner_size([1180.0, 664.0])
        .with_min_inner_size([980.0, 560.0])
        .with_decorations(false)
        .with_transparent(true)
        .with_resizable(false)
        .with_title("Cadance")
}

/// Шрифт, цвета, размеры текста; возвращает текстуру фона.
pub fn setup(ctx: &egui::Context) -> Option<egui::TextureHandle> {
    let mut fonts = egui::FontDefinitions::default();
    fonts.font_data.insert("pixel".into(), Arc::new(egui::FontData::from_static(FONT)));
    fonts.families.get_mut(&egui::FontFamily::Proportional).unwrap().insert(0, "pixel".into());
    // запасной для знаков, которых нет в пиксельном
    if let Ok(data) = std::fs::read("C:\\Windows\\Fonts\\segoeui.ttf") {
        fonts.font_data.insert("segoe".into(), Arc::new(egui::FontData::from_owned(data)));
        fonts.families.get_mut(&egui::FontFamily::Proportional).unwrap().insert(1, "segoe".into());
    }
    ctx.set_fonts(fonts);
    let mut v = egui::Visuals::dark();
    v.panel_fill = Color32::TRANSPARENT;
    v.window_fill = PANEL;
    v.extreme_bg_color = Color32::from_rgb(4, 10, 36);
    v.selection.bg_fill = SEL;
    v.override_text_color = Some(Color32::from_rgb(226, 236, 255));
    for w in [&mut v.widgets.noninteractive, &mut v.widgets.inactive, &mut v.widgets.hovered, &mut v.widgets.active, &mut v.widgets.open] {
        w.corner_radius = egui::CornerRadius::ZERO;
    }
    v.widgets.inactive.bg_fill = Color32::from_rgb(20, 44, 120);
    v.widgets.inactive.weak_bg_fill = Color32::from_rgb(20, 44, 120);
    v.widgets.hovered.bg_fill = Color32::from_rgb(30, 66, 170);
    v.widgets.hovered.weak_bg_fill = Color32::from_rgb(30, 66, 170);
    v.widgets.active.bg_fill = SEL;
    v.widgets.active.weak_bg_fill = SEL;
    ctx.set_visuals(v);
    ctx.style_mut(|s| {
        use egui::{FontFamily::Proportional, TextStyle::*};
        s.text_styles.insert(Body, FontId::new(17.0, Proportional));
        s.text_styles.insert(Button, FontId::new(17.0, Proportional));
        s.text_styles.insert(Heading, FontId::new(28.0, Proportional));
        s.text_styles.insert(Small, FontId::new(13.0, Proportional));
        s.spacing.item_spacing = vec2(10.0, 9.0);
        s.spacing.button_padding = vec2(10.0, 5.0);
    });
    decode_png(BG_PNG).map(|(w, h, px)| ctx.load_texture("bg", egui::ColorImage::from_rgba_unmultiplied([w, h], &px), egui::TextureOptions::LINEAR))
}

impl App {
    /// Всё окно.
    pub fn draw(&mut self, ctx: &egui::Context, busy: bool) {
        let maxed = ctx.input(|i| i.viewport().maximized.unwrap_or(false));
        egui::CentralPanel::default().frame(egui::Frame::NONE).show(ctx, |ui| {
            let full = ui.max_rect();
            let p = ui.painter().clone();
            let inner = if maxed {
                p.rect_filled(full, 0.0, NAVY);
                full
            } else {
                stepped_box(&p, full, 5.0, EDGE_DIM, NAVY);
                full.shrink(5.0)
            };
            let top = Rect::from_min_max(inner.min, pos2(inner.max.x, inner.min.y + TOP_H));
            let nav = Rect::from_min_max(pos2(inner.min.x, top.max.y), pos2(inner.min.x + NAV_W, inner.max.y));
            let news = Rect::from_min_max(pos2(inner.max.x - NEWS_W, top.max.y), inner.max);
            let center = Rect::from_min_max(pos2(nav.max.x, top.max.y), pos2(news.min.x, inner.max.y - if maxed { 0.0 } else { 6.0 }));
            self.title_bar(ui, ctx, top, maxed);
            self.nav(ui, nav);
            self.center(ui, ctx, center, busy);
            p.rect_stroke(center, 0.0, egui::Stroke::new(2.0_f32, EDGE_DIM), egui::StrokeKind::Inside);
            self.news(ui, news);
        });
    }

    fn pass_ok(&self) -> bool {
        if self.pass.is_empty() { self.has_key() } else { self.pass.chars().count() >= auth::MIN_LEN }
    }

    fn title_bar(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, r: Rect, maxed: bool) {
        let p = ui.painter().clone();
        let drag = ui.interact(Rect::from_min_max(r.min, pos2(r.max.x - 150.0, r.max.y)), ui.id().with("drag"), Sense::click_and_drag());
        if drag.double_clicked() {
            ctx.send_viewport_cmd(egui::ViewportCommand::Maximized(!maxed));
        } else if drag.drag_started_by(egui::PointerButton::Primary) {
            ctx.send_viewport_cmd(egui::ViewportCommand::StartDrag);
        }
        bitmap(&p, pos2(r.min.x + 52.0, r.center().y), &IC_LOGO, 3.0, |c| match c {
            'g' => Color32::from_rgb(88, 200, 96),
            'w' => Color32::from_rgb(236, 244, 255),
            _ => Color32::from_rgb(52, 120, 255),
        });
        p.text(pos2(r.min.x + 84.0, r.center().y - 1.0), Align2::LEFT_CENTER, "Cadance", FontId::proportional(32.0), Color32::WHITE);
        let icons: [(&[&str], u8); 3] = [(&IC_MIN, 0), (&IC_MAX, 1), (&IC_CLOSE, 2)];
        for (i, (ic, what)) in icons.into_iter().enumerate() {
            let b = Rect::from_min_size(pos2(r.max.x - 150.0 + i as f32 * 46.0, r.min.y + 9.0), vec2(40.0, 34.0));
            let resp = ui.interact(b, ui.id().with(("win", i)), Sense::click());
            if resp.hovered() {
                stepped(&p, b, 3.0, if what == 2 { Color32::from_rgb(214, 58, 72) } else { Color32::from_rgb(26, 56, 150) });
            }
            bitmap(&p, b.center(), ic, 2.0, |_| Color32::WHITE);
            if resp.clicked() {
                ctx.send_viewport_cmd(match what {
                    0 => egui::ViewportCommand::Minimized(true),
                    1 => egui::ViewportCommand::Maximized(!maxed),
                    _ => egui::ViewportCommand::Close,
                });
            }
        }
    }

    fn nav(&mut self, ui: &mut egui::Ui, r: Rect) {
        let p = ui.painter().clone();
        let items: [(Page, &str, &[&str]); 3] = [(Page::Home, "Главная", &IC_HOME), (Page::Profile, "Профиль", &IC_USER), (Page::Settings, "Настройки", &IC_GEAR)];
        for (i, (page, name, ic)) in items.into_iter().enumerate() {
            let b = Rect::from_min_size(pos2(r.min.x + 8.0, r.min.y + 14.0 + i as f32 * 110.0), vec2(r.width() - 14.0, 96.0));
            let resp = ui.interact(b, ui.id().with(("nav", i)), Sense::click());
            let sel = self.page == page;
            if sel {
                stepped_box(&p, b, 3.0, EDGE, SEL);
            } else if resp.hovered() {
                stepped_box(&p, b, 3.0, EDGE_DIM, Color32::from_rgb(14, 32, 100));
            }
            let c = if sel || resp.hovered() { Color32::WHITE } else { Color32::from_rgb(196, 210, 240) };
            bitmap(&p, pos2(b.center().x, b.min.y + 36.0), ic, 4.0, |_| c);
            p.text(pos2(b.center().x, b.max.y - 20.0), Align2::CENTER_CENTER, name, FontId::proportional(15.0), c);
            if resp.clicked() {
                self.page = page;
            }
        }
    }

    fn news(&mut self, ui: &mut egui::Ui, r: Rect) {
        let p = ui.painter().clone();
        p.text(pos2(r.min.x + 22.0, r.min.y + 38.0), Align2::LEFT_CENTER, "Новости", FontId::proportional(34.0), Color32::WHITE);
        // источника новостей пока нет — пустое состояние, без выдуманных карточек
        let card = Rect::from_min_max(pos2(r.min.x + 16.0, r.min.y + 80.0), pos2(r.max.x - 16.0, r.min.y + 250.0));
        stepped_box(&p, card, 4.0, EDGE_DIM, PANEL);
        p.text(pos2(card.center().x, card.center().y - 14.0), Align2::CENTER_CENTER, "Пока новостей нет", FontId::proportional(19.0), Color32::WHITE);
        p.text(pos2(card.center().x, card.center().y + 16.0), Align2::CENTER_CENTER, "Здесь появятся новости сервера", FontId::proportional(13.0), Color32::from_rgb(150, 172, 226));
    }

    /// Скин игрока (вид спереди), если он выбрал свой.
    fn figure(&mut self, ctx: &egui::Context, p: &Painter, area: Rect) {
        if self.skin_tex.is_none() {
            let f = skin::dir(&Paths::new().game()).join("skin.png");
            let t = std::fs::read(f).ok().and_then(|b| decode_png(&b)).filter(|(w, h, _)| *w == 64 && (*h == 64 || *h == 32)).map(|(w, h, px)| {
                (ctx.load_texture("skin", egui::ColorImage::from_rgba_unmultiplied([w, h], &px), egui::TextureOptions::NEAREST), h)
            });
            self.skin_tex = Some(t);
        }
        let Some(Some((tex, th))) = &self.skin_tex else { return };
        let (th, new) = (*th as f32, *th == 64);
        let k = (area.height() * 0.62 / 32.0).floor().clamp(4.0, 14.0);
        let o = pos2((area.center().x - 8.0 * k).round(), (area.center().y - 15.0 * k).round());
        let aw = if self.slim && new { 3.0 } else { 4.0 };
        // (куда x,y; откуда x,y; ширина, высота; отразить)
        let mut parts: Vec<(f32, f32, f32, f32, f32, f32, bool)> = vec![
            (4.0, 0.0, 8.0, 8.0, 8.0, 8.0, false),
            (4.0, 8.0, 20.0, 20.0, 8.0, 12.0, false),
            (4.0 - aw, 8.0, 44.0, 20.0, aw, 12.0, false),
            (4.0, 20.0, 4.0, 20.0, 4.0, 12.0, false),
        ];
        if new {
            parts.push((12.0, 8.0, 36.0, 52.0, aw, 12.0, false));
            parts.push((8.0, 20.0, 20.0, 52.0, 4.0, 12.0, false));
            // второй слой
            parts.push((4.0, 8.0, 20.0, 36.0, 8.0, 12.0, false));
            parts.push((4.0 - aw, 8.0, 44.0, 36.0, aw, 12.0, false));
            parts.push((12.0, 8.0, 52.0, 52.0, aw, 12.0, false));
            parts.push((4.0, 20.0, 4.0, 36.0, 4.0, 12.0, false));
            parts.push((8.0, 20.0, 4.0, 52.0, 4.0, 12.0, false));
        } else {
            parts.push((12.0, 8.0, 44.0, 20.0, 4.0, 12.0, true));
            parts.push((8.0, 20.0, 4.0, 20.0, 4.0, 12.0, true));
        }
        parts.push((4.0, 0.0, 40.0, 8.0, 8.0, 8.0, false)); // шлем/волосы
        for (dx, dy, sx, sy, w, h, flip) in parts {
            let dst = Rect::from_min_size(pos2(o.x + dx * k, o.y + dy * k), vec2(w * k, h * k));
            let (u0, u1) = (sx / 64.0, (sx + w) / 64.0);
            let uv = Rect::from_min_max(pos2(if flip { u1 } else { u0 }, sy / th), pos2(if flip { u0 } else { u1 }, (sy + h) / th));
            p.image(tex.id(), dst, uv, Color32::WHITE);
        }
    }

    fn center(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, r: Rect, busy: bool) {
        let p = ui.painter().with_clip_rect(r);
        if let Some(bg) = &self.bg {
            // картинка заполняет область целиком, лишнее обрезается
            let [tw, th] = bg.size();
            let (ta, ra) = (tw as f32 / th as f32, r.width() / r.height());
            let uv = if ra > ta {
                let v = ta / ra;
                Rect::from_min_max(pos2(0.0, (1.0 - v) / 2.0), pos2(1.0, (1.0 + v) / 2.0))
            } else {
                let u = ra / ta;
                Rect::from_min_max(pos2((1.0 - u) / 2.0, 0.0), pos2((1.0 + u) / 2.0, 1.0))
            };
            p.image(bg.id(), r, uv, Color32::WHITE);
        } else {
            p.rect_filled(r, 0.0, Color32::from_rgb(12, 40, 190));
        }
        match self.page {
            Page::Home => self.home(ui, ctx, &p, r, busy),
            Page::Profile => {
                let b = sheet(&p, r, "Профиль");
                ui.scope_builder(egui::UiBuilder::new().max_rect(b), |ui| self.profile(ui, busy));
            }
            Page::Settings => {
                let b = sheet(&p, r, "Настройки");
                ui.scope_builder(egui::UiBuilder::new().max_rect(b), |ui| self.settings(ui, busy));
            }
        }
    }

    fn home(&mut self, ui: &mut egui::Ui, ctx: &egui::Context, p: &Painter, r: Rect, busy: bool) {
        self.figure(ctx, p, Rect::from_min_max(r.min, pos2(r.max.x, r.max.y - 150.0)));
        let ok = valid_nick(&self.cfg.nick) && self.pass_ok();
        let b = Rect::from_center_size(pos2(r.center().x, r.max.y - 78.0), vec2(360.0, 80.0));
        let resp = ui.interact(b, ui.id().with("play"), if busy { Sense::hover() } else { Sense::click() });
        let fill = if busy {
            Color32::from_rgb(96, 128, 176)
        } else if resp.hovered() {
            Color32::from_rgb(190, 238, 255)
        } else {
            ACCENT
        };
        stepped(p, b.translate(vec2(0.0, 5.0)), 5.0, Color32::from_rgb(20, 60, 170)); // тень снизу
        stepped_box(p, b, 5.0, Color32::from_rgb(232, 248, 255), fill);
        if busy {
            p.text(b.center(), Align2::CENTER_CENTER, "Подготовка…", FontId::proportional(32.0), INK);
        } else {
            // треугольник ступеньками
            let (tx, ty, s) = (b.min.x + 78.0, b.center().y, 4.0);
            for i in 0..6 {
                let h = (6 - i) as f32 * 2.0 * s;
                p.rect_filled(Rect::from_min_size(pos2(tx + i as f32 * s * 1.5, ty - h / 2.0), vec2(s * 1.5, h)), 0.0, INK);
            }
            p.text(pos2(b.min.x + 138.0, ty - 1.0), Align2::LEFT_CENTER, "Играть", FontId::proportional(42.0), INK);
        }
        if resp.clicked() {
            if ok {
                self.play(ctx)
            } else {
                self.page = Page::Profile
            }
        }
        // строка состояния над кнопкой: подсказка, ход загрузки или итог
        let g = self.prog.lock().unwrap();
        let (line, warn) = if !valid_nick(&self.cfg.nick) {
            ("Укажи ник в профиле".to_string(), true)
        } else if !self.pass_ok() {
            ("Укажи пароль в профиле".to_string(), true)
        } else {
            (g.status.clone(), g.status.starts_with("Ошибка"))
        };
        if !line.is_empty() {
            let s = Rect::from_center_size(pos2(r.center().x, b.min.y - 34.0), vec2((r.width() - 80.0).min(560.0), 36.0));
            stepped_box(p, s, 3.0, EDGE_DIM, Color32::from_rgba_unmultiplied(6, 14, 50, 232));
            if g.total > 0 && busy {
                let f = (g.done as f32 / g.total as f32).clamp(0.0, 1.0);
                let bar = s.shrink(5.0);
                p.rect_filled(Rect::from_min_size(bar.min, vec2(bar.width() * f, bar.height())), 0.0, SEL);
            }
            let mut t = line;
            if t.chars().count() > 58 {
                t = t.chars().take(57).collect::<String>() + "…";
            }
            p.text(s.center(), Align2::CENTER_CENTER, t, FontId::proportional(15.0), if warn { WARN } else { Color32::WHITE });
        }
    }

    fn profile(&mut self, ui: &mut egui::Ui, busy: bool) {
        egui::Grid::new("prof").num_columns(2).spacing([16.0, 12.0]).show(ui, |ui| {
            ui.label("Ник");
            ui.add_enabled(!busy, egui::TextEdit::singleline(&mut self.cfg.nick).desired_width(280.0).char_limit(16));
            ui.end_row();
            ui.label("Пароль");
            let hint = if self.has_key() { "сохранён — вводить не нужно" } else { "введи пароль (новый ник — придумай)" };
            ui.add_enabled(!busy, egui::TextEdit::singleline(&mut self.pass).password(true).desired_width(280.0).hint_text(hint));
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
                ui.label(egui::RichText::new(m).small().color(if *ok { Color32::LIGHT_GREEN } else { Color32::LIGHT_RED }));
                ui.end_row();
            }
        });
        ui.add_space(6.0);
        if !valid_nick(&self.cfg.nick) {
            ui.label(egui::RichText::new("Ник: 3–16 символов, латиница, цифры, _").color(WARN).small());
        } else if !self.pass_ok() {
            ui.label(egui::RichText::new(format!("Пароль: не короче {} символов. Первый вход с новым ником его запомнит", auth::MIN_LEN)).color(WARN).small());
        }
    }

    fn settings(&mut self, ui: &mut egui::Ui, busy: bool) {
        egui::Grid::new("set").num_columns(2).spacing([16.0, 10.0]).show(ui, |ui| {
            ui.label("Сервер");
            ui.add_enabled(!busy, egui::TextEdit::singleline(&mut self.cfg.server).desired_width(280.0));
            ui.end_row();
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
        ui.add_space(4.0);
        ui.horizontal(|ui| {
            if ui.button("Папка OptiFine").clicked() {
                let d = Paths::new().optifine_dir();
                std::fs::create_dir_all(&d).ok();
                let _ = std::process::Command::new("explorer").arg(d).spawn();
            }
            if ui.button("Скачать OptiFine").clicked() {
                // официальная страница скачивания нужной версии; файл ляжет в «Загрузки», лаунчер найдёт его сам
                let _ = std::process::Command::new("explorer").arg("https://optifine.net/adloadx?f=OptiFine_1.8.9_HD_U_M5.jar").spawn();
            }
            if ui.button("Замеры").clicked() {
                let d = Paths::new().game().join("bench");
                std::fs::create_dir_all(&d).ok();
                let _ = std::process::Command::new("explorer").arg(d).spawn();
            }
            if ui.button("Папка игры").clicked() {
                let d = Paths::new().game();
                std::fs::create_dir_all(&d).ok();
                let _ = std::process::Command::new("explorer").arg(d).spawn();
            }
        });
        let g = self.prog.lock().unwrap();
        if !g.log.is_empty() {
            ui.add_space(4.0);
            egui::ScrollArea::vertical().stick_to_bottom(true).show(ui, |ui| {
                for l in g.log.iter().rev().take(30).collect::<Vec<_>>().into_iter().rev() {
                    ui.label(egui::RichText::new(l).small().weak());
                }
            });
        }
    }
}

/// Панель страницы поверх фона; возвращает область для содержимого.
fn sheet(p: &Painter, r: Rect, title: &str) -> Rect {
    p.rect_filled(r, 0.0, Color32::from_black_alpha(110));
    let b = r.shrink2(vec2(36.0, 28.0));
    stepped_box(p, b, 4.0, EDGE, Color32::from_rgb(8, 18, 62));
    p.text(pos2(b.min.x + 26.0, b.min.y + 34.0), Align2::LEFT_CENTER, title, FontId::proportional(30.0), Color32::WHITE);
    Rect::from_min_max(pos2(b.min.x + 26.0, b.min.y + 66.0), pos2(b.max.x - 26.0, b.max.y - 18.0))
}
