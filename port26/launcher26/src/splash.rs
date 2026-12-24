//! Окно загрузки после «Играть» — часы и переходы без рисования (общие для окна egui ui/boot.rs и окна Mac через
//! capi.rs): сколько прошло, дошло ли до первого кадра игры, где встало окно игры, что рисовать сейчас (Look).
//! Как устроены переходы — в ui/boot.rs. Выключить: `"boot_screen": false` в settings.json или CADANCE26_BOOT_SCREEN=0.
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

/// Докуда кольцо лаунчера доходит к первому кадру игры; Splash.java начинает отсюда.
pub const FROM: f64 = 0.21;
pub const INTRO: f64 = 0.75;
pub const MORPH: f64 = 0.55;
pub const FADE: f64 = 0.30;

/// Часы окна загрузки (без места окна лаунчера — оно у каждого окна своё).
#[derive(Clone, Copy, Debug)]
pub struct Clock {
    pub start: Instant,
    /// первый кадр игры
    pub frame: Option<Instant>,
    /// сколько обычно идёт до первого кадра (прошлые запуски), с
    pub expect: f64,
    /// когда последний раз смотрели журнал игры (раз в 150 мс)
    pub checked: Instant,
    /// окно игры на экране: x, y, ширина, высота — пиксели экрана
    pub game: Option<[f32; 4]>,
    /// когда нажали «Играть» (часы файлов): журнал прошлой игры, записанный раньше, не считается
    pub since: std::time::SystemTime,
}

impl Clock {
    pub fn new(now: Instant, expect: f64) -> Self {
        let ago = Instant::now().saturating_duration_since(now);
        Clock { start: now, frame: None, expect, checked: now, game: None, since: std::time::SystemTime::now() - ago }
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
pub fn step(b: &mut Clock, log: &Path, root: &Path, now: Instant) {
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
pub fn ring(b: &Clock, now: Instant) -> f64 {
    if b.frame.is_some() {
        return FROM;
    }
    let e = now.duration_since(b.start).as_secs_f64() / b.expect;
    (FROM * (1. - (-2.3 * e).exp()) / (1. - (-2.3f64).exp())).min(FROM)
}

pub fn look(b: &Clock, now: Instant) -> Look {
    let t = now.duration_since(b.start).as_secs_f64();
    let portal = ease_in_out(t / (INTRO * 0.85)) as f32;
    let show = ease_out((t - INTRO * 0.35) / (INTRO * 0.65)) as f32;
    let (mut alpha, mut morph, mut done) = (1f32, None, false);
    if let Some(f) = b.frame {
        // переход не раньше конца входа: быстрый запуск не обрывает анимацию
        let since = if t < INTRO { 0. } else { now.duration_since(f).as_secs_f64().min(t - INTRO) };
        // окно игры уже стоит без рамки ровно на месте окна загрузки (loader26 Join.place) с тем же экраном загрузки —
        // окну лаунчера достаточно коротко раствориться и уйти; перетекание — только если игра встала не туда
        let _ = &mut morph;
        let fade_from = 0.15;
        alpha = 1. - ease_in_out((since - fade_from) / FADE) as f32;
        done = since >= fade_from + FADE;
    }
    Look { portal, show, alpha, morph, ring: ring(b, now), done }
}
