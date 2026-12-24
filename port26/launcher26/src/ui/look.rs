//! Оформление Cadance (launcher-tauri/ui/style.css, launcher-jar Look.java): цвета, шрифт Monocraft, картинки, ступенчатые
//! углы, панель «девятью кусками», градиенты и тени. Всё, чего нет в egui (градиенты, размытие, фильтры картинок),
//! готовится на процессоре в текстуры нужного размера (с учётом масштаба экрана) и кэшируется. Размеры — пиксели CSS
//! (окно 1180×664).
use eframe::egui::{self, Color32, ColorImage, FontId, Painter, Pos2, Rect, TextureHandle, TextureOptions, Vec2};
use image::{imageops, RgbaImage};
use std::collections::HashMap;

pub const W: f32 = 1180.;
pub const H: f32 = 664.;

pub const fn hex(c: u32) -> Color32 {
    Color32::from_rgb((c >> 16) as u8, (c >> 8) as u8, c as u8)
}
/// Цвет с прозрачностью; готовая альфа — в гамма-пространстве, как в CSS (egui умножает в линейном — ярче).
pub fn rgba(c: u32, a: f32) -> Color32 {
    let m = |v: u32| ((v & 255) as f32 * a).round() as u8;
    Color32::from_rgba_premultiplied(m(c >> 16), m(c >> 8), m(c), (a * 255.).round() as u8)
}
pub const NAVY: Color32 = hex(0x070d2c);
pub const EDGE: Color32 = hex(0x3a80ff);
pub const EDGE_DIM: Color32 = hex(0x1c3a96);
pub const SEL: Color32 = hex(0x1848e2);
pub const ACCENT: Color32 = hex(0x8adeff);
pub const INK: Color32 = hex(0x081442);
pub const TEXT: Color32 = hex(0xe2ecff);
pub const MUTED: Color32 = hex(0x96ace2);
pub const WARN: Color32 = hex(0xffc478);
pub const OK: Color32 = hex(0x90ee90);
pub const WHITE: Color32 = Color32::WHITE;
pub fn veil() -> Color32 {
    rgba(0x070d2c, 0.93)
}

macro_rules! asset {
    ($p:literal) => {
        include_bytes!(concat!("../../assets/ui/", $p)) as &[u8]
    };
}
pub const BG: &[u8] = asset!("img/bg.png");
pub const LOGO: &[u8] = asset!("img/logo.png");
pub const PLAY: &[u8] = asset!("img/play.png");
pub const PANEL: &[u8] = asset!("img/panel.png");
pub const NAV_ON: &[u8] = asset!("img/nav_on.png");
pub const IC_HOME: &[u8] = asset!("img/ic_home.png");
pub const IC_PROFILE: &[u8] = asset!("img/ic_profile.png");
pub const IC_SETTINGS: &[u8] = asset!("img/ic_settings.png");
pub const W_MIN: &[u8] = asset!("img/w_min.png");
pub const W_CLOSE: &[u8] = asset!("img/w_close.png");
pub const SRV_ODYSSEY: &[u8] = asset!("img/servers/odyssey.png");
pub const SRV_NEBULA: &[u8] = asset!("img/servers/nebula.png");
pub const SRV_OUTPOST: &[u8] = asset!("img/servers/outpost.png");
const FONT: &[u8] = asset!("fonts/Monocraft.ttf");
const FONT_BOLD: &[u8] = asset!("fonts/Monocraft-Bold.ttf");

/// Monocraft (OFL) — обычный и жирный; запасные — шрифты egui (знаки, которых нет в Monocraft).
pub fn fonts(ctx: &egui::Context) {
    let mut f = egui::FontDefinitions::default();
    f.font_data.insert("mono".into(), egui::FontData::from_static(FONT).into());
    f.font_data.insert("mono-b".into(), egui::FontData::from_static(FONT_BOLD).into());
    let fallback: Vec<String> = f.families[&egui::FontFamily::Proportional].clone();
    let mut r = vec!["mono".to_string()];
    r.extend(fallback.iter().cloned());
    let mut b = vec!["mono-b".to_string()];
    b.extend(fallback.iter().cloned());
    f.families.insert(egui::FontFamily::Proportional, r.clone());
    f.families.insert(egui::FontFamily::Name("r".into()), r);
    f.families.insert(egui::FontFamily::Name("b".into()), b);
    ctx.set_fonts(f);
}
pub fn f(size: f32) -> FontId {
    FontId::new(size, egui::FontFamily::Name("r".into()))
}
pub fn b(size: f32) -> FontId {
    FontId::new(size, egui::FontFamily::Name("b".into()))
}

// ---------------------------------------------------------------- рисование в egui

/// Надпись: top — верх строки (как в Chrome: базовая линия = top + round(0,8889·размер)), x — левый край. Ширина — в ответе.
/// По буквам: egui округляет шаг каждой буквы до пикселя (Monocraft 13 px шире на 4 %), а Chrome и Java2D — нет.
pub fn text(p: &Painter, s: &str, font: FontId, c: Color32, x: f32, top: f32) -> f32 {
    let base = (top + (font.size * 0.888888).round()).round();
    let mut cx = x;
    for ch in s.chars() {
        let adv = p.fonts(|f| f.glyph_width(&font, ch));
        if !ch.is_whitespace() {
            let g = p.layout_no_wrap(ch.to_string(), font.clone(), c);
            let g0 = g.rows.first().and_then(|r| r.glyphs.first()).map_or(font.size * 0.888888, |gl| gl.pos.y);
            p.galley(Pos2::new(cx.round(), base - g0), g, c);
        }
        cx += adv;
    }
    cx - x
}
pub fn width(p: &Painter, s: &str, font: FontId) -> f32 {
    p.fonts(|f| s.chars().map(|ch| f.glyph_width(&font, ch)).sum())
}
pub fn center(p: &Painter, s: &str, font: FontId, c: Color32, x: f32, w: f32, top: f32) {
    let tw = width(p, s, font.clone());
    text(p, s, font, c, x + (w - tw) / 2., top);
}
/// С обрезкой «…», если не влезает в max.
pub fn ellipsis(p: &Painter, s: &str, font: FontId, max: f32) -> String {
    if width(p, s, font.clone()) <= max {
        return s.to_string();
    }
    let mut v: Vec<char> = s.chars().collect();
    while !v.is_empty() && width(p, &(v.iter().collect::<String>() + "…"), font.clone()) > max {
        v.pop();
    }
    v.into_iter().collect::<String>() + "…"
}
/// Перенос по словам в ширину max.
pub fn wrap(p: &Painter, s: &str, font: FontId, max: f32) -> Vec<String> {
    let mut out = Vec::new();
    for para in s.split('\n') {
        let mut line = String::new();
        for w in para.split(' ') {
            let t = if line.is_empty() { w.to_string() } else { format!("{line} {w}") };
            if line.is_empty() || width(p, &t, font.clone()) <= max {
                line = t;
            } else {
                out.push(std::mem::replace(&mut line, w.to_string()));
            }
        }
        out.push(line);
    }
    out
}

pub fn rect(x: f32, y: f32, w: f32, h: f32) -> Rect {
    Rect::from_min_size(Pos2::new(x, y), Vec2::new(w, h))
}
pub fn fill(p: &Painter, x: f32, y: f32, w: f32, h: f32, c: Color32) {
    if w > 0. && h > 0. {
        p.rect_filled(rect(x, y, w, h), 0., c);
    }
}
/// Прямоугольник со ступенчатыми углами (две ступеньки s на угол) — пятью полосами без наложений.
pub fn step(p: &Painter, x: f32, y: f32, w: f32, h: f32, s: f32, c: Color32) {
    let (r, bt) = (x + w, y + h);
    fill(p, x + 2. * s, y, w - 4. * s, s, c);
    fill(p, x + s, y + s, w - 2. * s, s, c);
    fill(p, x, y + 2. * s, w, h - 4. * s, c);
    fill(p, x + s, bt - 2. * s, w - 2. * s, s, c);
    fill(p, x + 2. * s, bt - s, r - x - 4. * s, s, c);
}
/// .box: рамка e толщиной bw, заливка f (у заливки ступенька всегда 4).
pub fn boxed(p: &Painter, x: f32, y: f32, w: f32, h: f32, s: f32, bw: f32, e: Color32, f: Color32) {
    step(p, x, y, w, h, s, e);
    step(p, x + bw, y + bw, w - 2. * bw, h - 2. * bw, 4., f);
}

/// Флажок как в Chrome (13×13, accent-color #3a80ff).
pub fn checkbox(p: &Painter, x: f32, y: f32, on: bool) {
    let r = rect(x + 0.5, y + 0.5, 12., 12.);
    if on {
        p.rect_filled(r, 2., EDGE);
        let s = egui::Stroke::new(1.8_f32, WHITE);
        p.line_segment([Pos2::new(x + 3.2, y + 6.8), Pos2::new(x + 5.6, y + 9.2)], s);
        p.line_segment([Pos2::new(x + 5.6, y + 9.2), Pos2::new(x + 10., y + 4.)], s);
    } else {
        p.rect_filled(r, 2., WHITE);
        p.rect_stroke(r, 2., egui::Stroke::new(1_f32, hex(0x767676)), egui::StrokeKind::Inside);
    }
}
/// Переключатель (radio) как в Chrome.
pub fn radio(p: &Painter, x: f32, y: f32, on: bool) {
    let c = Pos2::new(x + 6.5, y + 6.5);
    if on {
        p.circle_filled(c, 6.5, EDGE);
        p.circle_stroke(c, 4.3, egui::Stroke::new(1.4_f32, WHITE));
    } else {
        p.circle_filled(c, 6.5, WHITE);
        p.circle_stroke(c, 6., egui::Stroke::new(1_f32, hex(0x767676)));
    }
}

/// Пиксельные буквы 5×7 (mcWord из app.js): жирные (§l), тень на точку вправо-вниз.
const MC: [(char, [&str; 7]); 15] = [
    ('И', ["#...#", "#...#", "#..##", "#.#.#", "##..#", "#...#", "#...#"]),
    ('Г', ["#####", "#....", "#....", "#....", "#....", "#....", "#...."]),
    ('Р', ["####.", "#...#", "#...#", "####.", "#....", "#....", "#...."]),
    ('А', [".###.", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"]),
    ('Т', ["#####", "..#..", "..#..", "..#..", "..#..", "..#..", "..#.."]),
    ('Ь', ["#....", "#....", "#....", "####.", "#...#", "#...#", "####."]),
    ('В', ["####.", "#...#", "#...#", "####.", "#...#", "#...#", "####."]),
    ('О', [".###.", "#...#", "#...#", "#...#", "#...#", "#...#", ".###."]),
    ('Й', ["..#..", ".....", "#...#", "#..##", "#.#.#", "##..#", "#...#"]),
    ('З', [".###.", "#...#", "....#", "..##.", "....#", "#...#", ".###."]),
    ('Е', ["#####", "#....", "#....", "####.", "#....", "#....", "#####"]),
    ('С', [".####", "#....", "#....", "#....", "#....", "#....", ".####"]),
    ('Х', ["#...#", "#...#", ".#.#.", "..#..", ".#.#.", "#...#", "#...#"]),
    ('Н', ["#...#", "#...#", "#...#", "#####", "#...#", "#...#", "#...#"]),
    ('Я', [".####", "#...#", "#...#", ".####", "..#.#", ".#..#", "#...#"]),
];
pub fn mc_word(p: &Painter, word: &str, px: f32, color: Color32, shadow: Color32, x: f32, y: f32, k: f32, c: Pos2) {
    // k — увеличение кнопки при наведении (вокруг центра c)
    let at = |v: Pos2| c + (v - c) * k;
    let mut x0 = 0.;
    for ch in word.chars() {
        if let Some((_, gl)) = MC.iter().find(|(m, _)| *m == ch) {
            for sh in [1., 0.] {
                let col = if sh == 1. { shadow } else { color };
                for (yy, row) in gl.iter().enumerate() {
                    for (xx, cell) in row.bytes().enumerate() {
                        if cell == b'#' {
                            // жирность — та же точка ещё раз на 1 правее (BOLD = 2), рисуем полосой 2 точки
                            let a = Pos2::new(x + (x0 + xx as f32 + sh) * px, y + (yy as f32 + sh) * px);
                            p.rect_filled(Rect::from_two_pos(at(a), at(a + Vec2::new(2. * px, px))), 0., col);
                        }
                    }
                }
            }
        }
        x0 += 7.;
    }
}

// ---------------------------------------------------------------- картинки и холст на процессоре

pub fn load(b: &[u8]) -> RgbaImage {
    image::load_from_memory_with_format(b, image::ImageFormat::Png).map(|i| i.to_rgba8()).unwrap_or_else(|_| RgbaImage::new(1, 1))
}
fn px(v: f32) -> u32 {
    (v.round() as u32).max(1)
}
/// Уменьшить/увеличить (качественно, с усреднением — как браузер).
pub fn scaled(img: &RgbaImage, w: u32, h: u32) -> RgbaImage {
    if img.width() == w && img.height() == h {
        return img.clone();
    }
    // в готовой альфе, иначе на краях прозрачного — тёмная кайма
    let mut pre = img.clone();
    for p in pre.pixels_mut() {
        let a = p[3] as u32;
        for c in 0..3 {
            p[c] = ((p[c] as u32 * a + 127) / 255) as u8;
        }
    }
    let mut o = imageops::resize(&pre, w, h, imageops::FilterType::Triangle);
    for p in o.pixels_mut() {
        let a = p[3] as u32;
        if a > 0 {
            for c in 0..3 {
                p[c] = ((p[c] as u32 * 255 + a / 2) / a).min(255) as u8;
            }
        }
    }
    o
}
/// CSS filter: brightness(b) saturate(s).
pub fn filter(src: &RgbaImage, bright: f32, sat: f32) -> RgbaImage {
    let s = sat;
    let m = [
        0.213 + 0.787 * s, 0.715 - 0.715 * s, 0.072 - 0.072 * s,
        0.213 - 0.213 * s, 0.715 + 0.285 * s, 0.072 - 0.072 * s,
        0.213 - 0.213 * s, 0.715 - 0.715 * s, 0.072 + 0.928 * s,
    ];
    let mut o = src.clone();
    for p in o.pixels_mut() {
        let (r, g, b) = (p[0] as f32, p[1] as f32, p[2] as f32);
        for (i, v) in p.0.iter_mut().take(3).enumerate() {
            *v = ((m[i * 3] * r + m[i * 3 + 1] * g + m[i * 3 + 2] * b) * bright).round().clamp(0., 255.) as u8;
        }
    }
    o
}
pub fn sat(c: Color32, s: f32) -> Color32 {
    let mut i = RgbaImage::new(1, 1);
    i.put_pixel(0, 0, image::Rgba([c.r(), c.g(), c.b(), 255]));
    let p = filter(&i, 1., s).get_pixel(0, 0).0;
    Color32::from_rgb(p[0], p[1], p[2])
}

/// Холст в готовой альфе (sRGB, как CSS): заливки фигур с градиентами, картинки.
pub struct Px {
    pub w: u32,
    pub h: u32,
    /// масштаб экрана: координаты — в пикселях CSS
    pub s: f32,
    d: Vec<[f32; 4]>,
}
pub type Paint<'a> = &'a dyn Fn(f32, f32) -> [f32; 4];

pub fn c4(c: Color32) -> [f32; 4] {
    // Color32 уже в готовой альфе
    [c.r() as f32 / 255., c.g() as f32 / 255., c.b() as f32 / 255., c.a() as f32 / 255.]
}

impl Px {
    pub fn new(w: f32, h: f32, s: f32) -> Self {
        let (pw, ph) = (px(w * s), px(h * s));
        Self { w: pw, h: ph, s, d: vec![[0.; 4]; (pw * ph) as usize] }
    }
    /// Залить фигуру inside (координаты CSS) краской paint; ss — сколько точек на пиксель по стороне (сглаживание).
    pub fn fill(&mut self, inside: &dyn Fn(f32, f32) -> bool, paint: Paint, ss: u32) {
        let n = (ss * ss) as f32;
        for j in 0..self.h {
            for i in 0..self.w {
                let mut cov = 0.;
                for sy in 0..ss {
                    for sx in 0..ss {
                        let x = (i as f32 + (sx as f32 + 0.5) / ss as f32) / self.s;
                        let y = (j as f32 + (sy as f32 + 0.5) / ss as f32) / self.s;
                        if inside(x, y) {
                            cov += 1.;
                        }
                    }
                }
                if cov == 0. {
                    continue;
                }
                let c = paint((i as f32 + 0.5) / self.s, (j as f32 + 0.5) / self.s);
                let k = cov / n;
                let d = &mut self.d[(j * self.w + i) as usize];
                let a = c[3] * k;
                for q in 0..4 {
                    d[q] = c[q] * k + d[q] * (1. - a);
                }
            }
        }
    }
    /// Картинка (уже нужного размера в пикселях устройства) в точку x, y (пиксели устройства), с прозрачностью и обрезкой.
    pub fn draw(&mut self, img: &RgbaImage, x: i32, y: i32, alpha: f32, clip: &dyn Fn(f32, f32) -> bool) {
        for (i, j, p) in img.enumerate_pixels() {
            let (tx, ty) = (x + i as i32, y + j as i32);
            if tx < 0 || ty < 0 || tx >= self.w as i32 || ty >= self.h as i32 {
                continue;
            }
            if !clip((tx as f32 + 0.5) / self.s, (ty as f32 + 0.5) / self.s) {
                continue;
            }
            let a = p[3] as f32 / 255. * alpha;
            let d = &mut self.d[(ty as u32 * self.w + tx as u32) as usize];
            for q in 0..3 {
                d[q] = p[q] as f32 / 255. * a + d[q] * (1. - a);
            }
            d[3] = a + d[3] * (1. - a);
        }
    }
    /// object-fit: cover в прямоугольник (CSS), object-position px% py%.
    pub fn cover(&mut self, img: &RgbaImage, x: f32, y: f32, w: f32, h: f32, ox: f32, oy: f32, clip: &dyn Fn(f32, f32) -> bool) {
        let k = (w / img.width() as f32).max(h / img.height() as f32);
        let (iw, ih) = (img.width() as f32 * k, img.height() as f32 * k);
        let sc = scaled(img, px(iw * self.s), px(ih * self.s));
        let (dx, dy) = ((x + (w - iw) * ox) * self.s, (y + (h - ih) * oy) * self.s);
        let inside = |a: f32, b: f32| a >= x && b >= y && a < x + w && b < y + h && clip(a, b);
        self.draw(&sc, dx.round() as i32, dy.round() as i32, 1., &inside);
    }
    pub fn image(&self) -> ColorImage {
        let mut v = Vec::with_capacity(self.d.len() * 4);
        for p in &self.d {
            for q in p {
                v.push((q * 255.).round().clamp(0., 255.) as u8);
            }
        }
        ColorImage::from_rgba_premultiplied([self.w as usize, self.h as usize], &v)
    }
    pub fn rgba(&self) -> RgbaImage {
        let mut o = RgbaImage::new(self.w, self.h);
        for (i, p) in o.pixels_mut().enumerate() {
            let d = self.d[i];
            let a = d[3];
            for q in 0..3 {
                p[q] = if a > 0. { (d[q] / a * 255.).round().clamp(0., 255.) as u8 } else { 0 };
            }
            p[3] = (a * 255.).round() as u8;
        }
        o
    }
}

/// Точка внутри ступенчатого прямоугольника.
pub fn in_step(x: f32, y: f32, w: f32, h: f32, s: f32) -> impl Fn(f32, f32) -> bool {
    move |px, py| {
        if px < x || py < y || px >= x + w || py >= y + h {
            return false;
        }
        let dx = (px - x).min(x + w - px);
        let dy = (py - y).min(y + h - py);
        !((dx < s && dy < 2. * s) || (dx < 2. * s && dy < s))
    }
}

fn mix(stops: &[(f32, [f32; 4])], t: f32) -> [f32; 4] {
    // остановки — в готовой альфе: смешивание как в CSS
    let t = t.clamp(stops[0].0, stops[stops.len() - 1].0);
    for w in stops.windows(2) {
        let ((a, ca), (b, cb)) = (w[0], w[1]);
        if t <= b {
            let u = if b > a { (t - a) / (b - a) } else { 1. };
            return [0, 1, 2, 3].map(|i| ca[i] + (cb[i] - ca[i]) * u);
        }
    }
    stops[stops.len() - 1].1
}
/// linear-gradient(deg, …) для прямоугольника — как в CSS.
pub fn linear(deg: f32, x: f32, y: f32, w: f32, h: f32, stops: Vec<(f32, Color32)>) -> impl Fn(f32, f32) -> [f32; 4] {
    let a = deg.to_radians();
    let (dx, dy) = (a.sin(), -a.cos());
    let len = (w * dx).abs() + (h * dy).abs();
    let (cx, cy) = (x + w / 2., y + h / 2.);
    let st: Vec<(f32, [f32; 4])> = stops.into_iter().map(|(t, c)| (t, c4(c))).collect();
    move |px, py| mix(&st, ((px - cx) * dx + (py - cy) * dy) / len + 0.5)
}
/// radial-gradient(ellipse at ox% oy%, …), размер farthest-corner — как в CSS.
pub fn radial(x: f32, y: f32, w: f32, h: f32, ox: f32, oy: f32, stops: Vec<(f32, Color32)>) -> impl Fn(f32, f32) -> [f32; 4] {
    let (cx, cy) = (x + w * ox, y + h * oy);
    let rx = (w * ox).max(w - w * ox) * std::f32::consts::SQRT_2;
    let ry = (h * oy).max(h - h * oy) * std::f32::consts::SQRT_2;
    let st: Vec<(f32, [f32; 4])> = stops.into_iter().map(|(t, c)| (t, c4(c))).collect();
    move |px, py| mix(&st, (((px - cx) / rx).powi(2) + ((py - cy) / ry).powi(2)).sqrt())
}

/// border-image: панель «девятью кусками» (углы не тянутся) размером w×h (CSS) при масштабе s.
pub fn nine(img: &RgbaImage, slice: f32, border: f32, w: f32, h: f32, s: f32) -> RgbaImage {
    let (pw, ph, bb) = (px(w * s), px(h * s), px(border * s));
    let f = bb as f32 / slice;
    let half = scaled(img, px(img.width() as f32 * f), px(img.height() as f32 * f));
    let (iw, ih) = (half.width(), half.height());
    let mut o = RgbaImage::new(pw, ph);
    let sx = [0, bb, iw - bb, iw];
    let sy = [0, bb, ih - bb, ih];
    let dx = [0, bb, pw - bb, pw];
    let dy = [0, bb, ph - bb, ph];
    for i in 0..3 {
        for j in 0..3 {
            let (sw, sh, tw, th) = (sx[i + 1] - sx[i], sy[j + 1] - sy[j], dx[i + 1] - dx[i], dy[j + 1] - dy[j]);
            if sw == 0 || sh == 0 || tw == 0 || th == 0 {
                continue;
            }
            let piece = imageops::crop_imm(&half, sx[i], sy[j], sw, sh).to_image();
            let piece = if (sw, sh) == (tw, th) { piece } else { scaled(&piece, tw, th) };
            imageops::replace(&mut o, &piece, dx[i] as i64, dy[j] as i64);
        }
    }
    o
}

/// filter: drop-shadow — размытая по альфе тень цвета col (σ = blur/2), с полями pad пикселей.
pub fn shadow(src: &RgbaImage, blur: f32, col: Color32, pad: u32) -> RgbaImage {
    let (w, h) = (src.width() + 2 * pad, src.height() + 2 * pad);
    let mut a = vec![0f32; (w * h) as usize];
    for (x, y, p) in src.enumerate_pixels() {
        a[((y + pad) * w + x + pad) as usize] = p[3] as f32 / 255.;
    }
    let sigma = blur / 2.;
    let r = (((12. * sigma * sigma / 3. + 1.).sqrt() - 1.) / 2.).round() as i32;
    let blur1 = |a: &[f32], horiz: bool| -> Vec<f32> {
        let mut o = vec![0f32; a.len()];
        let (n, m) = if horiz { (w as i32, h as i32) } else { (h as i32, w as i32) };
        let get = |i: i32, j: i32| -> f32 {
            if i < 0 || i >= n {
                0.
            } else if horiz {
                a[(j * w as i32 + i) as usize]
            } else {
                a[(i * w as i32 + j) as usize]
            }
        };
        let k = 1. / (2 * r + 1) as f32;
        for j in 0..m {
            let mut sum: f32 = (-r..=r).map(|i| get(i, j)).sum();
            for i in 0..n {
                let idx = if horiz { j * w as i32 + i } else { i * w as i32 + j };
                o[idx as usize] = sum * k;
                sum += get(i + r + 1, j) - get(i - r, j);
            }
        }
        o
    };
    if r > 0 {
        for _ in 0..3 {
            a = blur1(&a, true);
            a = blur1(&a, false);
        }
    }
    let mut o = RgbaImage::new(w, h);
    let ca = col.a() as f32 / 255.;
    let un = [col.r(), col.g(), col.b()].map(|v| if col.a() == 0 { 0 } else { (v as u32 * 255 / col.a() as u32).min(255) as u8 });
    for (i, p) in o.pixels_mut().enumerate() {
        *p = image::Rgba([un[0], un[1], un[2], (a[i] * ca * 255.).round().clamp(0., 255.) as u8]);
    }
    o
}

/// Текстуры окна: готовятся под масштаб экрана и хранятся до его смены.
#[derive(Default)]
pub struct Tex {
    ppp: f32,
    map: HashMap<String, TextureHandle>,
    raw: HashMap<&'static str, RgbaImage>,
}
impl Tex {
    pub fn src(&mut self, name: &'static str, b: &'static [u8]) -> &RgbaImage {
        self.raw.entry(name).or_insert_with(|| load(b))
    }
    /// Текстура name; нет — сделать make(масштаб).
    pub fn get(&mut self, ctx: &egui::Context, name: &str, make: impl FnOnce(&mut Self, f32) -> ColorImage) -> egui::TextureId {
        let ppp = ctx.pixels_per_point();
        if ppp != self.ppp {
            self.map.clear();
            self.ppp = ppp;
        }
        if let Some(t) = self.map.get(name) {
            return t.id();
        }
        let img = make(self, ppp);
        let t = ctx.load_texture(name, img, TextureOptions::LINEAR);
        let id = t.id();
        // онлайн режимов меняется — старые карточки не копить
        if self.map.len() > 80 {
            self.map.retain(|k, _| !k.starts_with("card:"));
        }
        self.map.insert(name.to_string(), t);
        id
    }
    /// Картинка из файла, растянутая в w×h (CSS).
    pub fn img(&mut self, ctx: &egui::Context, name: &'static str, b: &'static [u8], w: f32, h: f32) -> egui::TextureId {
        self.get(ctx, &format!("{name}:{w}x{h}"), |t, s| to_color(&scaled(t.src(name, b), px(w * s), px(h * s))))
    }
}
/// В текстуру: готовая альфа в гамма-пространстве (как CSS и Java2D), а не в линейном, как from_rgba_unmultiplied.
pub fn to_color(i: &RgbaImage) -> ColorImage {
    let mut v = i.as_raw().clone();
    for p in v.chunks_exact_mut(4) {
        let a = p[3] as u32;
        for c in &mut p[..3] {
            *c = ((*c as u32 * a + 127) / 255) as u8;
        }
    }
    ColorImage::from_rgba_premultiplied([i.width() as usize, i.height() as usize], &v)
}
pub fn image(p: &Painter, id: egui::TextureId, r: Rect, tint: Color32) {
    p.image(id, r, Rect::from_min_max(Pos2::ZERO, Pos2::new(1., 1.)), tint);
}
