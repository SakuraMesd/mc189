//! Окно загрузки после «Играть»: окно Minecraft появляется только через ~10 с (так устроена сама игра), поэтому
//! лаунчер сразу превращается в тот же экран загрузки, что рисует игра (loader26/Splash.java: фон, луна, кольцо из
//! 48 делений, надпись этапа). Кольцо до первого кадра игры идёт по времени прошлых запусков (launcher/boot_ms) и
//! доходит до FROM; игра продолжает кольцо с того же места (-Dhonoka.splashFrom). На первом кадре игры (строка
//! «[boot] … первый кадр» в журнале игры) лаунчер сворачивается, по закрытии игры — разворачивается.
//! Выключить: `"boot_screen": false` в settings.json или CADANCE26_BOOT_SCREEN=0.
use super::look::{self, rgba, Tex, H, W};
use eframe::egui::{self, Color32, Painter, Pos2, Rect, Shape, Stroke};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

/// Докуда кольцо лаунчера доходит к первому кадру игры; Splash.java начинает отсюда.
pub const FROM: f64 = 0.21;
/// Сколько окно загрузки ещё держится после первого кадра игры — чтобы не мигнул рабочий стол.
pub const HOLD: Duration = Duration::from_millis(1200);
const RING: usize = 48;
const SPLASH: &[u8] = include_bytes!("../../assets/ui/img/splash.png");
const SPLASH_BG: &[u8] = include_bytes!("../../assets/ui/img/splash_bg.png");
/// splash.txt загрузчика 1.8.9: имя → x, y, ширина, высота в splash.png (1024×1024)
const RECTS: [(&str, [f32; 4]); 3] = [("moon", [0., 0., 384., 384.]), ("title", [0., 388., 340., 72.]), ("open", [0., 464., 340., 36.])];

#[derive(Clone, Copy, Debug)]
pub struct Boot {
    pub start: Instant,
    /// первый кадр игры
    pub frame: Option<Instant>,
    /// сколько обычно идёт до первого кадра (прошлые запуски)
    pub expect: f64,
    /// когда последний раз смотрели журнал игры (раз в 150 мс)
    pub checked: Instant,
}

/// Шаг окна: посмотреть журнал игры (первый кадр — запомнить длительность), true — пора свернуть лаунчер.
pub fn step(b: &mut Boot, log: &Path, root: &Path, now: Instant) -> bool {
    if b.frame.is_none() && now.duration_since(b.checked) >= Duration::from_millis(150) {
        b.checked = now;
        if std::fs::read(log).is_ok_and(|t| first_frame(&t)) {
            b.frame = Some(now);
            remember(root, now.duration_since(b.start));
        }
    }
    b.frame.is_some_and(|f| now.duration_since(f) >= HOLD)
}

pub fn enabled(on: bool) -> bool {
    on && std::env::var("CADANCE26_BOOT_SCREEN").as_deref() != Ok("0")
}

fn boot_ms(root: &Path) -> PathBuf {
    root.join("launcher").join("boot_ms")
}

/// Сколько секунд до первого кадра у прошлого запуска (нет — 10,5 с).
pub fn expected(root: &Path) -> f64 {
    std::fs::read_to_string(boot_ms(root)).ok().and_then(|s| s.trim().parse::<u64>().ok()).map(|ms| (ms as f64 / 1000.).clamp(2., 60.)).unwrap_or(10.5)
}

pub fn remember(root: &Path, took: Duration) {
    let f = boot_ms(root);
    let _ = std::fs::create_dir_all(f.parent().unwrap());
    let _ = std::fs::write(f, took.as_millis().to_string());
}

/// Строка игры о первом кадре (loader26 Join.boot → stdout → журнал игры).
pub fn first_frame(log: &[u8]) -> bool {
    const K: &[u8] = "первый кадр".as_bytes();
    log.windows(K.len()).any(|w| w == K)
}

/// Кольцо: до первого кадра — по времени к FROM (быстро в начале, у FROM медленно, дальше не идёт); после — FROM.
pub fn ring(b: &Boot, now: Instant) -> f64 {
    if b.frame.is_some() {
        return FROM;
    }
    let e = now.duration_since(b.start).as_secs_f64() / b.expect;
    (FROM * (1. - (-2.3 * e).exp()) / (1. - (-2.3f64).exp())).min(FROM)
}

fn col(rgb: u32, a: f32) -> Color32 {
    rgba(rgb, a.clamp(0., 1.))
}

/// Как Splash.paint: фон «cover», вуаль, кольцо, луна, «Honoka», надпись этапа.
pub fn paint(ctx: &egui::Context, p: &Painter, tex: &mut Tex, ring: f64, secs: f64) {
    let (w, h) = (W, H);
    let bg = tex.img(ctx, "splash_bg", SPLASH_BG, w, h);
    look::image(p, bg, Rect::from_min_size(Pos2::ZERO, egui::vec2(w, h)), Color32::WHITE);
    p.rect_filled(Rect::from_min_size(Pos2::ZERO, egui::vec2(w, h)), 0., col(0x030612, 0.55));
    let un = h.min(w * 0.75) as f64;
    let (cx, cy, r) = (w as f64 / 2., h as f64 / 2. - un * 0.10, un * 0.185);
    let on = ring * RING as f64;
    let spin = (secs % 1.8) / 1.8 * RING as f64;
    let (half, inn, out) = (un * 0.0052, r - un * 0.011, r + un * 0.011);
    for i in 0..RING {
        let fi = i as f64;
        let lit = (on - fi).clamp(0., 1.);
        let d = ((spin - fi) % RING as f64 + RING as f64) % RING as f64;
        let tail = if d < 9. { 1. - d / 9. } else { 0. };
        let c = lit + (1. - lit) * tail * 0.45;
        let an = std::f64::consts::TAU * (fi + 0.5) / RING as f64;
        let (sx, sy) = (an.sin(), -an.cos());
        let pt = |x: f64, y: f64| Pos2::new(x as f32, y as f32);
        let pts = vec![
            pt(cx + sx * inn - sy * half, cy + sy * inn + sx * half),
            pt(cx + sx * out - sy * half, cy + sy * out + sx * half),
            pt(cx + sx * out + sy * half, cy + sy * out - sx * half),
            pt(cx + sx * inn + sy * half, cy + sy * inn - sx * half),
        ];
        let ch = |v: f64| ((v.min(1.)) * 255.).round() as u32;
        let rgb = ch(0.11 + 0.43 * c) << 16 | ch(0.23 + 0.64 * c) << 8 | ch(0.59 + 0.41 * c);
        p.add(Shape::convex_polygon(pts, col(rgb, (0.55 + 0.45 * c) as f32), Stroke::NONE));
    }
    let atlas = tex.get(ctx, "splash_atlas", |t, _| look::to_color(t.src("splash", SPLASH)));
    let m = r * 1.62;
    piece(p, atlas, "moon", cx - m / 2., cy - m / 2., m, 0xffffff, 1.);
    text(p, atlas, "title", cx, cy + r + un * 0.055, un * 0.085, 0xffffff);
    text(p, atlas, "open", cx, cy + r + un * 0.150, un * 0.042, 0x8adeff);
}

fn text(p: &Painter, atlas: egui::TextureId, name: &str, cx: f64, y: f64, height: f64, rgb: u32) {
    let Some(q) = rect_of(name) else { return };
    let width = height * q[2] as f64 / q[3] as f64;
    let (x, y, s) = ((cx - width / 2.).round(), y.round(), (height / 22.).round().max(1.));
    piece(p, atlas, name, x + s, y + s, height, 0x050b24, 0.8);
    piece(p, atlas, name, x, y, height, rgb, 1.);
}

fn piece(p: &Painter, atlas: egui::TextureId, name: &str, x: f64, y: f64, height: f64, rgb: u32, a: f32) {
    let Some(q) = rect_of(name) else { return };
    let r = Rect::from_min_size(Pos2::new(x as f32, y as f32), egui::vec2((height * q[2] as f64 / q[3] as f64) as f32, height as f32));
    let uv = Rect::from_min_max(Pos2::new(q[0] / 1024., q[1] / 1024.), Pos2::new((q[0] + q[2]) / 1024., (q[1] + q[3]) / 1024.));
    p.image(atlas, r, uv, col(rgb, a));
}

fn rect_of(name: &str) -> Option<[f32; 4]> {
    RECTS.iter().find(|(n, _)| *n == name).map(|(_, r)| *r)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ring_and_frame() {
        let t0 = Instant::now();
        let b = Boot { start: t0, frame: None, expect: 10., checked: t0 };
        assert!(ring(&b, t0) < 0.001);
        let mid = ring(&b, t0 + Duration::from_secs(5));
        let end = ring(&b, t0 + Duration::from_secs(10));
        assert!(mid > 0.1 && mid < end && (end - FROM).abs() < 1e-9, "{mid} {end}");
        assert!(ring(&b, t0 + Duration::from_secs(30)) <= FROM + 1e-9);
        assert_eq!(ring(&Boot { frame: Some(t0), ..b }, t0), FROM);
        assert!(first_frame("[boot] 1797769616322 первый кадр (от нажатия «Играть» 11318 мс)".as_bytes()));
        assert!(!first_frame(b"[boot] loader26"));
        let root = std::env::temp_dir().join(format!("cadance26-boot-{}", std::process::id()));
        assert_eq!(expected(&root), 10.5);
        remember(&root, Duration::from_millis(8200));
        assert_eq!(expected(&root), 8.2);
        let _ = std::fs::remove_dir_all(&root);
    }
}
