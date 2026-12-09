//! Вход на планету и выход на орбиту кораблём (docs/PLANETS-V3.md, разделы D.4 и E).
//!
//! Пилот в космосе подлетает к модели планеты ближе `TRIGGER` = 300 блоков (`s(p)`, `space::shell_dist`) — корабль
//! переходит в мир планеты; в мире планеты поднимается выше `Y_OUT` — выходит на орбиту (`s = 500`, нос от планеты).
//! Соответствие «направление от центра ↔ точка мира планеты» — раздел E.3 (`dir_to_xz` / `xz_to_dir`).
//!
//! Клиент версии 3 (`MC189|Hi` ≥ 3) играет анимацию: сервер шлёт `MC189|Planet` START, ждёт `MC189|PlanetC` READY
//! (не раньше 1 с после START; нет ответа — сам через `секунд + 1.5`), затем смена мира: ENV, COMMIT, столбцы, ARRIVED.
//! Старый клиент: смена мира сразу, корабль ставится `WARP_JUMP` (белая вспышка), строка в чат.
//! Рубильник `MC189_PLANETS=off`: вход запрещён, оболочка `s < 300` — мягкая стена (выход с планет работает).

use crate::proto::Buf;
use crate::space::{self, PType};
use crate::planet_world;
use std::f64::consts::PI;
use std::time::{Duration, Instant};

/// Срабатывание входа: расстояние до поверхности модели.
pub const TRIGGER: f64 = 300.0;
/// Выход: корабль ставится на этом расстоянии от модели.
pub const EXIT_S: f64 = 500.0;
/// Перезарядка входа и выхода после прибытия.
pub const COOLDOWN: Duration = Duration::from_secs(3);
/// READY раньше этого после START не принимается (ждём).
pub const READY_MIN: Duration = Duration::from_secs(1);
/// Нет READY — продолжаем сами через «секунд до белого» + столько.
pub const AUTO_EXTRA: f64 = 1.5;
/// Секунд до белого экрана у клиента (раскадровка F.3): вход — 2.6, выход — 2.4.
pub const IN_SECS: f32 = 2.6;
pub const OUT_SECS: f32 = 2.4;
/// Нос вниз при входе, градусы.
pub const DIVE_DEG: f64 = 20.0;
/// Место выхода занято блоками — наружу шагами по 64, до 20 шагов (как WARP_BACK_*).
pub const OUT_STEP: f64 = 64.0;
pub const OUT_TRIES: usize = 20;

/// Вход разрешён (рубильник `MC189_PLANETS=off` — нет).
pub fn enabled() -> bool {
    static ON: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
    *ON.get_or_init(|| {
        let off = std::env::var("MC189_PLANETS").is_ok_and(|v| v.trim().eq_ignore_ascii_case("off"));
        if off {
            println!("MC189_PLANETS=off: вход на планеты кораблём выключен");
        }
        !off
    })
}

/// Ближайшая к точке космоса планета: (ранг, s). Ранг — тот же, что у мира планеты (`planet_world::planet_wid`).
pub fn nearest(p: [f64; 3]) -> Option<(usize, f64)> {
    if !p.iter().all(|v| v.is_finite()) {
        return None;
    }
    space::planets().map(|b| space::shell_dist(b, p[0], p[1], p[2])).enumerate().min_by(|a, b| a.1.total_cmp(&b.1))
}

/// Точка космоса там, где мог стоять блок старой блочной планеты (`s ≤ A + 13`, зона `body` раздела G): блоков там
/// больше нет — страховка при входе в игру и при возврате из мира построек отправляет такого игрока в хаб (иначе он
/// упадёт в пустоте с горы или постройки на ~100 тысяч блоков).
pub fn in_old_planet(p: [f64; 3]) -> bool {
    p.iter().all(|v| v.is_finite()) && space::planets().any(|b| space::shell_dist(b, p[0], p[1], p[2]) <= b.amp as f64 + 13.0)
}

/// Центр и радиус планеты ранга rank в космосе.
pub fn body(rank: usize) -> ([f64; 3], f64) {
    let b = space::planets().nth(rank).expect("ранг планеты");
    ([b.x as f64, b.y as f64, b.z as f64], b.r as f64)
}

/// Направление (единичное) → точка (X, Z) мира с периодом w: долгота по X, широта по Z (E.3). X, Z в [0, w).
pub fn dir_to_xz(n: [f64; 3], w: f64) -> (f64, f64) {
    let lon = n[2].atan2(n[0]);
    let lat = n[1].clamp(-1.0, 1.0).asin();
    let c = |v: f64| {
        let v = v.rem_euclid(w);
        if v >= w || !v.is_finite() { 0.0 } else { v }
    };
    (c((lon / (2.0 * PI) + 0.5) * w), c((lat / PI + 0.5) * w))
}

/// Обратное: точка (X, Z) мира (любой образ) → направление от центра планеты.
pub fn xz_to_dir(x: f64, z: f64, w: f64) -> [f64; 3] {
    let (x, z) = (if x.is_finite() { x.rem_euclid(w) } else { 0.0 }, if z.is_finite() { z.rem_euclid(w) } else { 0.0 });
    let lon = (x / w - 0.5) * 2.0 * PI;
    let lat = (z / w - 0.5) * PI;
    [lat.cos() * lon.cos(), lat.sin(), lat.cos() * lon.sin()]
}

fn norm(v: [f64; 3]) -> Option<[f64; 3]> {
    let n = (v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).sqrt();
    (n.is_finite() && n > 1e-9).then(|| [v[0] / n, v[1] / n, v[2] / n])
}

/// Вход (E.3): корабль в точке космоса p, скорость подлёта vel → (место в мире планеты, нос).
/// Место: (X, Y_IN, Z) по направлению от центра; курс — проекция скорости на касательную плоскость
/// (восток → +X, север → +Z; нет — на +X), нос вниз на 20°.
pub fn entry_pose(rank: usize, p: [f64; 3], vel: [f64; 3]) -> ([f64; 3], [f64; 3]) {
    let pw = planet_world::get(rank);
    let (c, _) = body(rank);
    let n = norm([p[0] - c[0], p[1] - c[1], p[2] - c[2]]).unwrap_or([1.0, 0.0, 0.0]);
    let (x, z) = dir_to_xz(n, pw.w as f64);
    let lon = n[2].atan2(n[0]);
    let lat = n[1].clamp(-1.0, 1.0).asin();
    let east = [-lon.sin(), 0.0, lon.cos()];
    let north = [-lat.sin() * lon.cos(), lat.cos(), -lat.sin() * lon.sin()];
    let dot = |a: [f64; 3], b: [f64; 3]| a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    let (hx, hz) = (dot(vel, east), dot(vel, north));
    let hn = (hx * hx + hz * hz).sqrt();
    let (hx, hz) = if hn.is_finite() && hn > 1e-6 { (hx / hn, hz / hn) } else { (1.0, 0.0) };
    let (cd, sd) = (DIVE_DEG.to_radians().cos(), DIVE_DEG.to_radians().sin());
    ([x, pw.y_in() as f64, z], [hx * cd, -sd, hz * cd])
}

/// Выход (E.3): место (x, z) в мире планеты → точка космоса на `s = EXIT_S` над этим местом модели и направление
/// от планеты (нос). Блоки не проверяются (это делает вызывающий, отступая наружу по `n`).
pub fn exit_pose(rank: usize, x: f64, z: f64) -> ([f64; 3], [f64; 3]) {
    let pw = planet_world::get(rank);
    let (c, r) = body(rank);
    let n = xz_to_dir(x, z, pw.w as f64);
    let rho = (r + EXIT_S) / space::shell_norm(n);
    ([c[0] + n[0] * rho, c[1] + n[1] * rho, c[2] + n[2] * rho], n)
}

/// Направление перехода.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Dir {
    In,
    Out,
}

/// Идущий переход (клиент версии 3 ждёт READY). Корабль стоит, позы пилота не принимаются.
#[derive(Clone, Debug)]
pub struct Transit {
    pub dir: Dir,
    pub rank: usize,
    pub ship: i32,
    pub t0: Instant,
    /// клиент прислал READY
    pub ready: bool,
    /// куда ставить корабль: позиция и поворот
    pub dest: ([f64; 3], [f64; 4]),
}

impl Transit {
    pub fn secs(&self) -> f32 {
        match self.dir {
            Dir::In => IN_SECS,
            Dir::Out => OUT_SECS,
        }
    }
    /// Пора менять мир: READY пришёл и с START прошло не меньше 1 с — или READY нет, а прошло `секунд + 1.5`.
    pub fn due(&self, now: Instant) -> bool {
        let el = now.saturating_duration_since(self.t0);
        (self.ready && el >= READY_MIN) || el.as_secs_f64() >= self.secs() as f64 + AUTO_EXTRA
    }
}

/// Номер вида планеты в ENV (порядок `PType`).
pub fn type_id(t: PType) -> u8 {
    match t {
        PType::Living => 0,
        PType::Desert => 1,
        PType::Ice => 2,
        PType::Volcanic => 3,
        PType::Acid => 4,
        PType::Ai => 5,
    }
}

/// Цвета неба (зенит, горизонт) и тумана по виду планеты (RGB).
pub fn env_colors(t: PType) -> (u32, u32, u32) {
    match t {
        PType::Living => (0x3A6FD8, 0xA8C8F0, 0xC0D8F0),
        PType::Desert => (0x6A8FC8, 0xE8D8B0, 0xE0D0A8),
        PType::Ice => (0x5A80C0, 0xDDE8F5, 0xE8F0F8),
        PType::Volcanic => (0x301818, 0x8A3A20, 0x5A2A20),
        PType::Acid => (0x4A6A20, 0xB0C060, 0x9AB050),
        PType::Ai => (0x202838, 0x606878, 0x505868),
    }
}

fn pkt(op: u8) -> Buf {
    let mut b = Buf::packet(0x3F);
    b.string("MC189|Planet").u8(op);
    b
}

/// 0 ENV: ранг, название, вид, W, Y0, A, Y_OUT, небо-зенит, небо-горизонт, туман.
pub fn env_msg(rank: usize) -> Vec<u8> {
    let pw = planet_world::get(rank);
    let (zen, hor, fog) = env_colors(pw.t);
    let mut b = pkt(0);
    b.u8(rank as u8).string(pw.name).u8(type_id(pw.t)).i32(pw.w).i32(planet_world::Y0).i32(pw.amp).i32(pw.y_out());
    b.i32(zen as i32).i32(hor as i32).i32(fog as i32);
    b.take()
}

/// 1 START: направление (0 вход, 1 выход), ранг, секунд до белого, точка, куда смотреть.
pub fn start_msg(t: &Transit, look: [f64; 3]) -> Vec<u8> {
    let mut b = pkt(1);
    b.u8(if t.dir == Dir::In { 0 } else { 1 }).u8(t.rank as u8).f32(t.secs());
    b.f64(look[0]).f64(look[1]).f64(look[2]);
    b.take()
}

/// 2 COMMIT: позиция и поворот корабля в новом мире.
pub fn commit_msg(pos: [f64; 3], q: [f64; 4]) -> Vec<u8> {
    let mut b = pkt(2);
    b.f64(pos[0]).f64(pos[1]).f64(pos[2]);
    b.f32(q[0] as f32).f32(q[1] as f32).f32(q[2] as f32).f32(q[3] as f32);
    b.take()
}

/// 3 ARRIVED.
pub fn arrived_msg() -> Vec<u8> {
    pkt(3).take()
}

/// 4 ABORT: причина.
pub fn abort_msg(why: &str) -> Vec<u8> {
    pkt(4).string(why).take()
}

// ---------- MAP (op 5): карта планеты для текстуры модели и двойника поверхности (D.3, F.2) ----------

/// Малая карта — всем клиентам v3 при входе в космос (все девять планет).
pub const MAP_SMALL: usize = 64;
/// Большая — ближе `MAP_NEAR` к модели и в самом мире планеты.
pub const MAP_BIG: usize = 256;
/// Ближе этого (s, блоков) к модели — большая карта.
pub const MAP_NEAR: f64 = 5000.0;

/// 5 MAP: ранг u8, n u16, zlib(n·n·4: R, G, B, высота u8) — строки по Z (j), в строке по X (i); пиксель (i, j)
/// — столбец мира ((i + 0.5)/n·W, (j + 0.5)/n·W), как `planet_world::map`. Строится долго (256² — сотни мс): только
/// из фонового потока (`warm_maps`) или тестов.
pub fn map_msg(rank: usize, n: usize) -> Vec<u8> {
    let m = planet_world::map(rank, n);
    let mut raw = Vec::with_capacity(m.n * m.n * 4);
    for (c, h) in m.rgb.iter().zip(&m.height) {
        raw.extend_from_slice(&[(c >> 16) as u8, (c >> 8) as u8, *c as u8, *h]);
    }
    let mut z = flate2::write::ZlibEncoder::new(Vec::new(), flate2::Compression::default());
    std::io::Write::write_all(&mut z, &raw).expect("zlib в память");
    let packed = z.finish().expect("zlib в память");
    let mut b = pkt(5);
    b.u8(rank as u8).u16(m.n as u16);
    let mut out = b.take();
    out.extend_from_slice(&packed);
    out
}

type MapCache = std::sync::Mutex<std::collections::HashMap<(usize, usize), std::sync::Arc<Vec<u8>>>>;

fn map_cache() -> &'static MapCache {
    static C: std::sync::OnceLock<MapCache> = std::sync::OnceLock::new();
    C.get_or_init(Default::default)
}

/// Готовое сообщение MAP, если фоновый поток его уже собрал (без ожидания: соединение не стоит на сборке карты).
pub fn map_cached(rank: usize, n: usize) -> Option<std::sync::Arc<Vec<u8>>> {
    map_cache().lock().unwrap().get(&(rank, n)).cloned()
}

/// Фоновый поток при старте сервера: малые карты всех планет, затем большие. Сборка — вне замка кэша.
pub fn warm_maps() {
    std::thread::Builder::new()
        .name("planet-maps".into())
        .spawn(|| {
            let t = Instant::now();
            for n in [MAP_SMALL, MAP_BIG] {
                for rank in 0..planet_world::PLANET_COUNT {
                    let m = std::sync::Arc::new(map_msg(rank, n));
                    map_cache().lock().unwrap().insert((rank, n), m);
                }
            }
            let bytes: usize = map_cache().lock().unwrap().values().map(|m| m.len()).sum();
            println!("карты планет готовы: {:.1} с, {} КБ сообщений MAP", t.elapsed().as_secs_f64(), bytes / 1024);
        })
        .expect("поток карт планет");
}

/// Какую карту планеты rank слать клиенту v3: в космосе — малую всем, большую ближе `MAP_NEAR`; в мире планеты —
/// большую этой планеты. `sent` — что уже послано этой планете (0 — ничего). None — ничего нового.
pub fn map_want(rank: usize, in_planet: Option<usize>, space_s: Option<f64>, sent: usize) -> Option<usize> {
    let want = match (in_planet, space_s) {
        (Some(r), _) if r == rank => MAP_BIG,
        (Some(_), _) => 0,
        (None, Some(s)) if s.is_finite() && s < MAP_NEAR => MAP_BIG,
        (None, Some(_)) => MAP_SMALL,
        (None, None) => 0,
    };
    (want > sent).then_some(want)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Страховка: внутри модели и на старой поверхности (гора, дерево, руина до A + 13) — да; выше и вдали — нет.
    #[test]
    fn old_planet_zone_for_safety_net() {
        for (rank, b) in space::planets().enumerate() {
            let (c, r) = body(rank);
            let at = |s: f64| [c[0], c[1] + r + s, c[2]];
            for s in [-500.0, -1.0, 0.0, 20.0, b.amp as f64, b.amp as f64 + 12.9] {
                assert!(in_old_planet(at(s)), "ранг {rank}, s {s}");
            }
            for s in [b.amp as f64 + 13.5, 200.0, 300.0, 5000.0] {
                assert!(!in_old_planet(at(s)), "ранг {rank}, s {s}");
            }
        }
        assert!(!in_old_planet([0.5, 65.0, 0.5]));
        assert!(!in_old_planet([f64::NAN, 0.0, 0.0]));
        assert!(!in_old_planet([f64::INFINITY, 0.0, 0.0]));
    }

    #[test]
    fn shell_distance() {
        for (rank, b) in space::planets().enumerate() {
            let (c, r) = body(rank);
            assert_eq!((b.r as f64), r);
            // на осях — точно
            for (d, s) in [([1.0, 0.0, 0.0], 300.0), ([0.0, -1.0, 0.0], 0.0), ([0.0, 0.0, 1.0], 1234.0), ([-1.0, 0.0, 0.0], -100.0)] {
                let p = [c[0] + d[0] * (r + s), c[1] + d[1] * (r + s), c[2] + d[2] * (r + s)];
                let got = space::shell_dist(b, p[0], p[1], p[2]);
                assert!((got - s).abs() < 1e-6, "ранг {rank}: s {got}, ждали {s}");
            }
            // по диагонали: |d|₆ − r
            let t = 2000.0;
            let got = space::shell_dist(b, c[0] + t, c[1] + t, c[2] + t);
            assert!((got - (t * 3f64.powf(1.0 / 6.0) - r)).abs() < 1e-6);
            // ближайшая планета у её оси — она сама
            let (nr, ns) = nearest([c[0], c[1] + r + 299.0, c[2]]).unwrap();
            assert_eq!(nr, rank);
            assert!((ns - 299.0).abs() < 1e-6);
        }
        assert!(nearest([f64::NAN, 0.0, 0.0]).is_none());
        // база (0, 65, 0) далеко от всех планет
        assert!(nearest([0.0, 65.0, 0.0]).unwrap().1 > 10_000.0);
    }

    /// Блочные планеты космоса (до этапа 5) не выходят за s ≈ A + деревья и руины: в оболочке s = 120…300 кубов нет,
    /// значит вход срабатывает раньше, чем корабль коснётся блоков.
    #[test]
    fn trigger_before_voxel_planets() {
        let mut h = 777u64;
        let mut rnd = || {
            h = h.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            (h >> 11) as f64 / (1u64 << 53) as f64 * 2.0 - 1.0
        };
        for (rank, b) in space::planets().enumerate() {
            let (c, r) = body(rank);
            for i in 0..40 {
                let Some(n) = norm([rnd(), rnd(), rnd()]) else { continue };
                let s = 120.0 + (i % 8) as f64 * 25.0;
                let rho = (r + s) / space::shell_norm(n);
                let p = [c[0] + n[0] * rho, c[1] + n[1] * rho, c[2] + n[2] * rho];
                assert!((space::shell_dist(b, p[0], p[1], p[2]) - s).abs() < 1e-6);
                let (cx, cy, cz) = ((p[0].floor() as i32) >> 4, (p[1].floor() as i32) >> 4, (p[2].floor() as i32) >> 4);
                let cube = space::gen(cx, cy, cz, &space::none_platform);
                assert!(cube.map_or(true, |v| v.iter().all(|&b| b == crate::world::AIR)), "ранг {rank}: блоки на s = {s} в {p:?}");
            }
        }
    }

    #[test]
    fn mapping_round_trip() {
        let w = 5120.0;
        // точка → направление → точка (вне полюсов)
        for i in 0..40 {
            for k in 1..40 {
                let (x, z) = (i as f64 * w / 40.0 + 3.7, k as f64 * w / 40.0);
                let n = xz_to_dir(x, z, w);
                assert!((n[0] * n[0] + n[1] * n[1] + n[2] * n[2] - 1.0).abs() < 1e-12);
                let (x2, z2) = dir_to_xz(n, w);
                let dx = wrap_d(x2 - x, w);
                assert!(dx.abs() < 1e-6 && (z2 - z).abs() < 1e-6, "({x}, {z}) → ({x2}, {z2})");
            }
        }
        // направление → точка → направление
        let mut h = 12345u64;
        for _ in 0..500 {
            let mut rnd = || {
                h = h.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
                (h >> 11) as f64 / (1u64 << 53) as f64 * 2.0 - 1.0
            };
            let Some(n) = norm([rnd(), rnd(), rnd()]) else { continue };
            let (x, z) = dir_to_xz(n, w);
            assert!((0.0..w).contains(&x) && (0.0..w).contains(&z));
            let m = xz_to_dir(x, z, w);
            assert!((m[0] - n[0]).abs() < 1e-9 && (m[1] - n[1]).abs() < 1e-9 && (m[2] - n[2]).abs() < 1e-9, "{n:?} → {m:?}");
        }
        // образы: x + W и x − 2W дают то же направление
        let a = xz_to_dir(100.0, 2000.0, w);
        let b = xz_to_dir(100.0 + w, 2000.0 - 2.0 * w, w);
        assert!((a[0] - b[0]).abs() < 1e-9 && (a[1] - b[1]).abs() < 1e-9 && (a[2] - b[2]).abs() < 1e-9);
        // мусор — без паники
        let _ = xz_to_dir(f64::NAN, f64::INFINITY, w);
        let _ = dir_to_xz([f64::NAN, 0.0, 0.0], w);
    }

    fn wrap_d(d: f64, w: f64) -> f64 {
        (d + w / 2.0).rem_euclid(w) - w / 2.0
    }

    #[test]
    fn entry_and_exit_agree() {
        for rank in 0..planet_world::PLANET_COUNT {
            let pw = planet_world::get(rank);
            let (c, r) = body(rank);
            let b = space::planets().nth(rank).unwrap();
            // подлёт по +X к оси: центр карты, курс по умолчанию +X, нос вниз на 20°
            let p = [c[0] + r + 250.0, c[1], c[2]];
            let (pos, nose) = entry_pose(rank, p, [-1.0, 0.0, 0.0]);
            assert!((pos[0] - pw.w as f64 / 2.0).abs() < 1e-6 && (pos[2] - pw.w as f64 / 2.0).abs() < 1e-6, "{pos:?}");
            assert_eq!(pos[1], pw.y_in() as f64);
            assert!((nose[1] + DIVE_DEG.to_radians().sin()).abs() < 1e-9 && nose[0] > 0.9);
            // скорость на восток (+Z космоса у этой точки) → курс +X мира
            let (_, nose) = entry_pose(rank, p, [-1.0, 0.0, 1.0]);
            assert!(nose[0] > 0.9 && nose[2].abs() < 1e-9, "{nose:?}");
            // на север (+Y космоса) → курс +Z мира
            let (_, nose) = entry_pose(rank, p, [0.0, 1.0, 0.0]);
            assert!(nose[2] > 0.9 && nose[0].abs() < 1e-9, "{nose:?}");
            // выход над той же точкой: s = 500, направление то же, что у входа
            for (x, z) in [(pos[0], pos[2]), (17.0, 900.0), (pw.w as f64 - 1.0, 3.0 * pw.w as f64 / 4.0)] {
                let (q, n) = exit_pose(rank, x, z);
                let s = space::shell_dist(b, q[0], q[1], q[2]);
                assert!((s - EXIT_S).abs() < 1e-6, "ранг {rank}: s {s}");
                let (x2, z2) = dir_to_xz(n, pw.w as f64);
                assert!(wrap_d(x2 - x, pw.w as f64).abs() < 1e-6 && (z2 - z).abs() < 1e-6);
                // туда и обратно: вход с места выхода ставит в ту же точку мира
                let (back, _) = entry_pose(rank, q, [0.0; 3]);
                assert!(wrap_d(back[0] - x, pw.w as f64).abs() < 1e-6 && (back[2] - z).abs() < 1e-6);
            }
        }
    }

    #[test]
    fn state_machine() {
        let t0 = Instant::now();
        let mut t = Transit { dir: Dir::In, rank: 0, ship: 1, t0, ready: false, dest: ([0.0; 3], [0.0, 0.0, 0.0, 1.0]) };
        let at = |s: f64| t0 + Duration::from_secs_f64(s);
        // нет READY: ждём «секунд + 1.5»
        assert!(!t.due(at(0.0)));
        assert!(!t.due(at(2.6)));
        assert!(!t.due(at(4.0)));
        assert!(t.due(at(4.11)));
        // READY раньше 1 с — ждём до 1 с
        t.ready = true;
        assert!(!t.due(at(0.5)));
        assert!(t.due(at(1.0)));
        // выход: 2.4 + 1.5
        let o = Transit { dir: Dir::Out, ready: false, ..t.clone() };
        assert!(!o.due(at(3.8)));
        assert!(o.due(at(3.91)));
        // часы назад — без паники
        assert!(!Transit { t0: at(10.0), ready: false, ..t.clone() }.due(t0));
    }

    #[test]
    fn messages() {
        use crate::proto::Reader;
        let rd = |m: &[u8]| -> (String, Vec<u8>) {
            let mut r = Reader::new(m);
            assert_eq!(r.varint().unwrap(), 0x3F);
            (r.string(64).unwrap(), r.rest().to_vec())
        };
        let (ch, d) = rd(&env_msg(0));
        assert_eq!(ch, "MC189|Planet");
        let mut r = Reader::new(&d);
        assert_eq!(r.u8().unwrap(), 0);
        assert_eq!(r.u8().unwrap(), 0);
        assert_eq!(r.string(64).unwrap(), planet_world::get(0).name);
        let _t = r.u8().unwrap();
        assert_eq!(r.i32().unwrap(), planet_world::get(0).w);
        assert_eq!(r.i32().unwrap(), planet_world::Y0);
        assert_eq!(r.i32().unwrap(), planet_world::get(0).amp);
        assert_eq!(r.i32().unwrap(), planet_world::get(0).y_out());
        for _ in 0..3 {
            r.i32().unwrap();
        }
        assert!(r.rest().is_empty());
        let t = Transit { dir: Dir::Out, rank: 4, ship: 1, t0: Instant::now(), ready: false, dest: ([0.0; 3], [0.0, 0.0, 0.0, 1.0]) };
        let (_, d) = rd(&start_msg(&t, [1.0, 2.0, 3.0]));
        assert_eq!(&d[..3], &[1, 1, 4]);
        assert_eq!(d.len(), 3 + 4 + 24);
        let (_, d) = rd(&commit_msg([1.0, 2.0, 3.0], [0.0, 0.0, 0.0, 1.0]));
        assert_eq!(d.len(), 1 + 24 + 16);
        assert_eq!(rd(&arrived_msg()).1, vec![3]);
        let (_, d) = rd(&abort_msg("x"));
        assert_eq!(d, vec![4, 1, b'x']);
    }

    #[test]
    fn map_message() {
        use crate::proto::Reader;
        let m = map_msg(0, MAP_SMALL);
        let mut r = Reader::new(&m);
        assert_eq!(r.varint().unwrap(), 0x3F);
        assert_eq!(r.string(64).unwrap(), "MC189|Planet");
        let d = r.rest();
        assert_eq!(d[0], 5);
        assert_eq!(d[1], 0);
        assert_eq!(u16::from_be_bytes([d[2], d[3]]) as usize, MAP_SMALL);
        let mut raw = Vec::new();
        std::io::Read::read_to_end(&mut flate2::read::ZlibDecoder::new(&d[4..]), &mut raw).unwrap();
        assert_eq!(raw.len(), MAP_SMALL * MAP_SMALL * 4);
        let pm = planet_world::map(0, MAP_SMALL);
        for k in [0, 1, 77, MAP_SMALL * MAP_SMALL - 1] {
            let c = pm.rgb[k];
            assert_eq!(&raw[k * 4..k * 4 + 4], &[(c >> 16) as u8, (c >> 8) as u8, c as u8, pm.height[k]]);
        }
        // карта не одноцветная (рельеф и тень видны)
        let first = &raw[0..3];
        assert!(raw.chunks(4).filter(|p| &p[..3] != first).count() > MAP_SMALL * MAP_SMALL / 4);
        // что слать
        assert_eq!(map_want(3, None, Some(20_000.0), 0), Some(MAP_SMALL));
        assert_eq!(map_want(3, None, Some(20_000.0), MAP_SMALL), None);
        assert_eq!(map_want(3, None, Some(4_000.0), MAP_SMALL), Some(MAP_BIG));
        assert_eq!(map_want(3, None, Some(4_000.0), MAP_BIG), None);
        assert_eq!(map_want(3, None, Some(f64::NAN), 0), Some(MAP_SMALL));
        assert_eq!(map_want(3, Some(3), None, MAP_SMALL), Some(MAP_BIG));
        assert_eq!(map_want(3, Some(2), None, 0), None);
        assert_eq!(map_want(3, None, None, 0), None);
    }
}
