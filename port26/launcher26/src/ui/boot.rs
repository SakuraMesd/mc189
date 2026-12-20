//! Окно загрузки после «Играть» с переходами: лаунчер → экран загрузки → окно игры.
//!
//! 1. Вход (INTRO): от кнопки «Играть» раскрывается круг-портал, в нём — экран загрузки игры (loader26/Splash.java:
//!    фон, луна, кольцо из 48 делений, надпись); луна, кольцо и надписи выплывают с лёгким приближением.
//! 2. Загрузка: кольцо идёт по времени прошлого запуска (launcher/boot_ms) до FROM; игра продолжает его с того же места
//!    (-Dhonoka.splashFrom). Окно лаунчера — поверх всех, чтобы окно игры появилось ПОД ним.
//! 3. Выход: первый кадр игры («[boot] … первый кадр» в журнале, перед ней «окно игры x y w h масштаб») — окно лаунчера
//!    перетекает (MORPH) в размер и место окна игры, где тот же экран загрузки, и растворяется (FADE). Потом лаунчер
//!    сворачивается и возвращает свой размер; по закрытии игры разворачивается.
//! Выключить: `"boot_screen": false` в settings.json или CADANCE26_BOOT_SCREEN=0.
use super::look::{self, rgba, Tex};
use eframe::egui::{self, epaint::Vertex, Color32, Mesh, Painter, Pos2, Rect, Shape, Stroke};
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

/// Докуда кольцо лаунчера доходит к первому кадру игры; Splash.java начинает отсюда.
pub const FROM: f64 = 0.21;
pub const INTRO: f64 = 0.75;
pub const MORPH: f64 = 0.55;
pub const FADE: f64 = 0.40;
/// Центр кнопки «Играть» в окне лаунчера (draw.rs: rect(283, 539.4, 400, 85.6)) — оттуда раскрывается портал.
pub const PLAY_AT: Pos2 = Pos2::new(483., 582.2);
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
    /// сколько обычно идёт до первого кадра (прошлые запуски), с
    pub expect: f64,
    /// когда последний раз смотрели журнал игры (раз в 150 мс)
    pub checked: Instant,
    /// окно игры на экране: x, y, ширина, высота — пиксели экрана
    pub game: Option<[f32; 4]>,
    /// окно лаунчера до перехода (точки egui) — откуда перетекать и куда вернуться
    pub home: Option<Rect>,
    /// когда нажали «Играть» (часы файлов): журнал прошлой игры, записанный раньше, не считается
    pub since: std::time::SystemTime,
    /// весь экран (точки egui): окно загрузки раскрывается на него сразу — окно игры под ним не видно, пока пустое
    pub screen: Option<Rect>,
}

impl Boot {
    pub fn new(now: Instant, expect: f64) -> Self {
        let ago = Instant::now().saturating_duration_since(now);
        Boot { start: now, frame: None, expect, checked: now, game: None, home: None, screen: None, since: std::time::SystemTime::now() - ago }
    }
}

/// Что рисовать сейчас.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Look {
    /// портал от кнопки: 0..1 (1 — окно целиком)
    pub portal: f32,
    /// луна, кольцо, надписи: 0..1
    pub show: f32,
    /// всё окно: 1 — непрозрачное, 0 — растворилось
    pub alpha: f32,
    /// переход в окно игры: 0..1 (None — ещё не начался)
    pub morph: Option<f32>,
    pub ring: f64,
    /// всё, пора свернуться
    pub done: bool,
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

/// «окно игры x y w h масштаб» из журнала игры (Join.windowRect).
pub fn game_rect(log: &str) -> Option<[f32; 4]> {
    let l = log.lines().rev().find_map(|l| l.split("окно игры ").nth(1))?;
    let v: Vec<f32> = l.split_whitespace().take(4).filter_map(|t| t.trim_end_matches(|c: char| !c.is_ascii_digit()).parse().ok()).collect();
    (v.len() == 4 && v[2] > 50. && v[3] > 50.).then(|| [v[0], v[1], v[2], v[3]])
}

/// Посмотреть журнал игры (раз в 150 мс): первый кадр — запомнить длительность и место окна игры.
pub fn step(b: &mut Boot, log: &Path, root: &Path, now: Instant) {
    if b.frame.is_none() && now.duration_since(b.checked) >= Duration::from_millis(150) {
        b.checked = now;
        // журнал прошлой игры (новый создаётся чуть позже нажатия) — не наш: там «первый кадр» прошлого запуска
        let fresh = std::fs::metadata(log).and_then(|m| m.modified()).is_ok_and(|m| m + Duration::from_millis(500) >= b.since); // часы файлов Windows идут шагами
        if let Ok(t) = std::fs::read(log).map_err(|_| ()).and_then(|t| if fresh { Ok(t) } else { Err(()) }) {
            if first_frame(&t) {
                b.frame = Some(now);
                b.game = game_rect(&String::from_utf8_lossy(&t));
                remember(root, now.duration_since(b.start));
            }
        }
    }
}

fn ease_out(t: f64) -> f64 {
    1. - (1. - t.clamp(0., 1.)).powi(3)
}
pub fn ease_in_out(t: f64) -> f64 {
    let t = t.clamp(0., 1.);
    if t < 0.5 { 4. * t * t * t } else { 1. - (-2. * t + 2.).powi(3) / 2. }
}

/// Кольцо до первого кадра: быстро в начале, у FROM медленно, дальше не идёт.
pub fn ring(b: &Boot, now: Instant) -> f64 {
    if b.frame.is_some() {
        return FROM;
    }
    let e = now.duration_since(b.start).as_secs_f64() / b.expect;
    (FROM * (1. - (-2.3 * e).exp()) / (1. - (-2.3f64).exp())).min(FROM)
}

pub fn look(b: &Boot, now: Instant) -> Look {
    let t = now.duration_since(b.start).as_secs_f64();
    let portal = ease_in_out(t / (INTRO * 0.85)) as f32;
    let show = ease_out((t - INTRO * 0.35) / (INTRO * 0.65)) as f32;
    let (mut alpha, mut morph, mut done) = (1f32, None, false);
    if let Some(f) = b.frame {
        // переход не раньше конца входа: быстрый запуск не обрывает анимацию
        let since = if t < INTRO { 0. } else { now.duration_since(f).as_secs_f64().min(t - INTRO) };
        if b.game.is_some() {
            morph = Some(ease_in_out(since / MORPH) as f32);
        }
        let fade_from = if b.game.is_some() { MORPH } else { 0.3 };
        alpha = 1. - ease_in_out((since - fade_from) / FADE) as f32;
        done = since >= fade_from + FADE;
    }
    Look { portal, show, alpha, morph, ring: ring(b, now), done }
}

/// Окно лаунчера на этом кадре перехода: от home к окну игры (в точках egui; ppp — пикселей на точку).
pub fn morph_rect(home: Rect, game: [f32; 4], ppp: f32, k: f32) -> Rect {
    let g = Rect::from_min_size(Pos2::new(game[0] / ppp, game[1] / ppp), egui::vec2(game[2] / ppp, game[3] / ppp));
    Rect::from_min_max(home.min.lerp(g.min, k), home.max.lerp(g.max, k))
}

fn col(rgb: u32, a: f32) -> Color32 {
    rgba(rgb, a.clamp(0., 1.))
}

/// Как Splash.paint, в окне любого размера (r — окно в точках).
pub fn paint(ctx: &egui::Context, p: &Painter, tex: &mut Tex, r: Rect, at: Pos2, lk: &Look, secs: f64, status: &str) {
    let (w, h) = (r.width(), r.height());
    let a = lk.alpha;
    let bg = tex.get(ctx, "splash_bg_full", |t, _| look::to_color(t.src("splash_bg", SPLASH_BG)));
    // фон «cover» — в круге портала (сетка-веер из текстуры), целиком — прямоугольником
    let (bw, bh) = (1672f32, 941f32);
    let k = (w / bw).max(h / bh);
    let uv = |q: Pos2| Pos2::new(0.5 + (q.x - r.center().x) / (bw * k), 0.5 + (q.y - r.center().y) / (bh * k));
    let tint = col(0xffffff, a);
    let veil = col(0x030612, 0.55 * a);
    if lk.portal >= 1. {
        p.image(bg, r, Rect::from_min_max(uv(r.min), uv(r.max)), tint);
        p.rect_filled(r, 0., veil);
    } else {
        let far = [r.left_top(), r.right_top(), r.left_bottom(), r.right_bottom()].iter().map(|c| c.distance(at)).fold(0., f32::max);
        let rad = far * lk.portal;
        if rad < 1. {
            return;
        }
        let mut m = Mesh::with_texture(bg);
        let mut v = Mesh::default();
        m.vertices.push(Vertex { pos: at, uv: uv(at), color: tint });
        v.vertices.push(Vertex { pos: at, uv: egui::epaint::WHITE_UV, color: veil });
        let n = 96u32;
        for i in 0..=n {
            let an = std::f32::consts::TAU * i as f32 / n as f32;
            let q = at + egui::vec2(an.cos(), an.sin()) * rad;
            m.vertices.push(Vertex { pos: q, uv: uv(q), color: tint });
            v.vertices.push(Vertex { pos: q, uv: egui::epaint::WHITE_UV, color: veil });
            if i > 0 {
                m.indices.extend([0, i, i + 1]);
                v.indices.extend([0, i, i + 1]);
            }
        }
        p.add(Shape::mesh(m));
        p.add(Shape::mesh(v));
        // кромка портала — тонкое голубое кольцо
        p.circle_stroke(at, rad, Stroke::new(2.5, col(0x8adeff, 0.6 * (1. - lk.portal) * a)));
    }
    let s = lk.show * a;
    if s <= 0.003 {
        return;
    }
    let grow = 0.92 + 0.08 * lk.show as f64;
    let un = h.min(w * 0.75) as f64 * grow;
    let (cx, cy, rr) = (r.center().x as f64, r.min.y as f64 + h as f64 / 2. - un * 0.10, un * 0.185);
    let on = lk.ring * RING as f64;
    let spin = (secs % 1.8) / 1.8 * RING as f64;
    let (half, inn, out) = (un * 0.0052, rr - un * 0.011, rr + un * 0.011);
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
        p.add(Shape::convex_polygon(pts, col(rgb, (0.55 + 0.45 * c) as f32 * s), Stroke::NONE));
    }
    let atlas = tex.get(ctx, "splash_atlas", |t, _| look::to_color(t.src("splash", SPLASH)));
    let m = rr * 1.62;
    piece(p, atlas, "moon", cx - m / 2., cy - m / 2., m, 0xffffff, s);
    text(p, atlas, "title", cx, cy + rr + un * 0.055, un * 0.085, 0xffffff, s);
    text(p, atlas, "open", cx, cy + rr + un * 0.150, un * 0.042, 0x8adeff, s);
    if !status.is_empty() {
        // первая установка или проверка файлов — видно, что идёт
        let y = (cy + rr + un * 0.215) as f32;
        p.text(Pos2::new(cx as f32, y), egui::Align2::CENTER_TOP, status, look::f(13.), col(0x96ace2, s));
    }
}

fn text(p: &Painter, atlas: egui::TextureId, name: &str, cx: f64, y: f64, height: f64, rgb: u32, a: f32) {
    let Some(q) = rect_of(name) else { return };
    let width = height * q[2] as f64 / q[3] as f64;
    let (x, y, s) = ((cx - width / 2.).round(), y.round(), (height / 22.).round().max(1.));
    piece(p, atlas, name, x + s, y + s, height, 0x050b24, 0.8 * a);
    piece(p, atlas, name, x, y, height, rgb, a);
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
        let b = Boot::new(t0, 10.);
        assert!(ring(&b, t0) < 0.001);
        let mid = ring(&b, t0 + Duration::from_secs(5));
        let end = ring(&b, t0 + Duration::from_secs(10));
        assert!(mid > 0.1 && mid < end && (end - FROM).abs() < 1e-9, "{mid} {end}");
        assert!(ring(&b, t0 + Duration::from_secs(30)) <= FROM + 1e-9);
        assert!(first_frame("[boot] 1797769616322 первый кадр (от нажатия «Играть» 11318 мс)".as_bytes()));
        assert!(!first_frame(b"[boot] loader26"));
        let log = "x\n[boot] 1797769616300 окно игры 0 31 3440 1369 1.0\n[boot] 1797769616322 первый кадр\n";
        assert_eq!(game_rect(log), Some([0., 31., 3440., 1369.]));
        assert_eq!(game_rect("<log4j:Message><![CDATA[[STDOUT]: [boot] 1 окно игры 10 20 1280 720 1.25]]>"), Some([10., 20., 1280., 720.]));
        assert_eq!(game_rect("[boot] окно игры: java.lang.Error"), None);
        let root = std::env::temp_dir().join(format!("cadance26-boot-{}", std::process::id()));
        assert_eq!(expected(&root), 10.5);
        remember(&root, Duration::from_millis(8200));
        assert_eq!(expected(&root), 8.2);
        // журнал прошлой игры с «первым кадром» — не считается; новый — считается
        let log = root.join("game.log");
        std::fs::write(&log, "[boot] 1 первый кадр\n").unwrap();
        std::thread::sleep(Duration::from_millis(700));
        let mut b = Boot::new(Instant::now(), 10.);
        b.checked -= Duration::from_secs(1);
        step(&mut b, &log, &root, Instant::now());
        assert!(b.frame.is_none(), "старый журнал принят за первый кадр");
        std::fs::write(&log, "[boot] 2 окно игры 1293 480 854 480 1.0\n[boot] 2 первый кадр\n").unwrap();
        b.checked -= Duration::from_secs(1);
        step(&mut b, &log, &root, Instant::now());
        assert!(b.frame.is_some() && b.game == Some([1293., 480., 854., 480.]));
        let _ = std::fs::remove_dir_all(&root);
    }

    /// Вход раскрывается порталом, выход — перетекание и растворение; без места окна игры — сразу растворение.
    #[test]
    fn transitions() {
        let t0 = Instant::now();
        let at = |s: f64| t0 + Duration::from_secs_f64(s);
        let mut b = Boot::new(t0, 10.);
        let l0 = look(&b, t0);
        assert!(l0.portal < 0.01 && l0.show < 0.01 && l0.alpha == 1. && l0.morph.is_none() && !l0.done);
        let l1 = look(&b, at(INTRO));
        assert!(l1.portal >= 1. && l1.show > 0.99, "{l1:?}");
        b.frame = Some(at(5.));
        b.game = Some([0., 0., 1920., 1080.]);
        assert_eq!(look(&b, at(5.)).morph, Some(0.));
        let half = look(&b, at(5. + MORPH / 2.));
        assert!(half.morph.unwrap() > 0.3 && half.morph.unwrap() < 0.7 && half.alpha == 1.);
        let fading = look(&b, at(5. + MORPH + FADE / 2.));
        assert!(fading.alpha < 0.9 && fading.alpha > 0.1 && !fading.done);
        assert!(look(&b, at(5. + MORPH + FADE + 0.01)).done);
        b.game = None;
        assert!(look(&b, at(5.)).morph.is_none() && look(&b, at(5. + 0.3 + FADE + 0.01)).done);
        let r = morph_rect(Rect::from_min_size(Pos2::new(370., 388.), egui::vec2(1180., 664.)), [0., 0., 1920., 1080.], 1., 1.);
        assert_eq!(r, Rect::from_min_size(Pos2::ZERO, egui::vec2(1920., 1080.)));
    }
}

/// Экран, на котором окно лаунчера (по его центру; размер монитора — из egui).
pub fn screen_of(home: Rect, monitor: egui::Vec2) -> Rect {
    let c = home.center();
    let o = Pos2::new((c.x / monitor.x).floor() * monitor.x, (c.y / monitor.y).floor() * monitor.y);
    Rect::from_min_size(o, monitor)
}
