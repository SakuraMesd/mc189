//! Замыкание миров планет (docs/PLANETS-V3.md B.2): игрок ходит в неограниченных координатах, мир периодичен
//! по X и Z с периодом W. Три правила:
//! - `canon` — координата в [0, W): ключи хранилищ (сундуки, печи, поставленные блоки), запись на диск;
//! - `delta` — кратчайшая разность в [−W/2, W/2): любое сравнение двух позиций;
//! - `near` / `shift` — образ точки, ближайший к зрителю: всё, что уходит зрителю.
//! В незамкнутых мирах (Земля, космос, мир построек) все функции — тождество: поведение побайтно прежнее.

/// Период мира wid по X и Z (None — мир не замкнут).
pub fn period(wid: usize) -> Option<i32> {
    crate::planet_world::wrap_of(wid)
}

/// Координата блока в [0, W).
pub fn canon_i(wid: usize, v: i32) -> i32 {
    match period(wid) {
        Some(w) => v.rem_euclid(w),
        None => v,
    }
}

/// Координата в [0, W).
pub fn canon(wid: usize, v: f64) -> f64 {
    match period(wid) {
        Some(w) if v.is_finite() => {
            let c = v.rem_euclid(w as f64);
            // rem_euclid у f64 может дать ровно W из-за округления
            if c >= w as f64 { 0.0 } else { c }
        }
        _ => v,
    }
}

/// Ключ хранилища (мир, x, y, z) с каноническими x и z.
pub fn canon_key(k: (usize, i32, i32, i32)) -> (usize, i32, i32, i32) {
    (k.0, canon_i(k.0, k.1), k.2, canon_i(k.0, k.3))
}

/// Сдвиг (кратный W), который надо прибавить к точке, чтобы получить её образ, ближайший к зрителю.
/// Разность образа и зрителя — в [−W/2, W/2). Неконечные значения — без сдвига.
pub fn shift(wid: usize, viewer: f64, point: f64) -> f64 {
    match period(wid) {
        Some(w) if viewer.is_finite() && point.is_finite() => {
            let w = w as f64;
            -((point - viewer + w / 2.0) / w).floor() * w
        }
        _ => 0.0,
    }
}

/// Тот же сдвиг целым числом (для кадра Frame и номеров блоков); за пределами i32 — насыщение, без паники.
pub fn shift_i(wid: usize, viewer: f64, point: f64) -> i32 {
    shift(wid, viewer, point) as i32
}

/// Образ точки, ближайший к зрителю.
pub fn near(wid: usize, viewer: f64, point: f64) -> f64 {
    point + shift(wid, viewer, point)
}

/// Образ блока, ближайший к зрителю (по центру блока).
#[allow(dead_code)] // для модулей и этапов 3–4; проверен тестом
pub fn near_i(wid: usize, viewer: f64, point: i32) -> i32 {
    point.saturating_add(shift_i(wid, viewer, point as f64 + 0.5))
}

/// Кратчайшая разность a − b (в [−W/2, W/2) у замкнутого мира).
pub fn delta(wid: usize, a: f64, b: f64) -> f64 {
    near(wid, b, a) - b
}

/// Через сколько блоков движения зрителя по X или Z пересчитать образы того, что ему послано один раз
/// (предметы, стоящие корабли, метки). Пока зритель ближе RESYNC к месту последней рассылки, образ всего, что
/// ближе к нему, чем `W/2 − RESYNC` (≥ 1152 при W ≥ 2560, больше наибольшей дальности 1040), остаётся верным.
pub const RESYNC: f64 = 128.0;

/// Зритель ушёл от места последней рассылки (old) настолько, что образы пора пересчитать.
pub fn resync_due(wid: usize, old: (f64, f64), new: (f64, f64)) -> bool {
    period(wid).is_some() && !((new.0 - old.0).abs() < RESYNC && (new.1 - old.1).abs() < RESYNC)
}

/// Образ точки p (x, z) у зрителя в new не тот, что был у зрителя в old — точку надо послать заново.
pub fn image_moved(wid: usize, old: (f64, f64), new: (f64, f64), p: (f64, f64)) -> bool {
    shift(wid, old.0, p.0) != shift(wid, new.0, p.0) || shift(wid, old.1, p.1) != shift(wid, new.1, p.1)
}

/// Образ столбца (номер чанка) cx, ближайший к столбцу зрителя pcx.
pub fn near_chunk(wid: usize, pcx: i32, cx: i32) -> i32 {
    match period(wid) {
        Some(w) => {
            let n = (w >> 4) as i64;
            let d = (cx as i64 - pcx as i64 + n / 2).rem_euclid(n) - n / 2;
            (pcx as i64 + d).clamp(i32::MIN as i64, i32::MAX as i64) as i32
        }
        None => cx,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::planet_world::{get, planet_wid};

    #[test]
    fn flat_worlds_are_identity() {
        for wid in 0..3 {
            assert_eq!(canon(wid, -12345.5), -12345.5);
            assert_eq!(canon_i(wid, -7), -7);
            assert_eq!(delta(wid, 10.0, 9000.0), 10.0 - 9000.0);
            assert_eq!(near(wid, 0.0, 1.0e6), 1.0e6);
            assert_eq!(near_i(wid, 0.0, -99999), -99999);
            assert_eq!(near_chunk(wid, 0, 5000), 5000);
            assert_eq!(canon_key((wid, -5, 3, 70000)), (wid, -5, 3, 70000));
        }
    }

    #[test]
    fn world_set_then_get_other_image_one_file() {
        // B.4: set(x) затем get(x + W) — тот же блок; на диске один канонический файл
        use crate::world::{World, WorldKind};
        let dir = std::env::temp_dir().join(format!("mc189-wrap-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let w = get(3).w;
        let mut wd = World::new(dir.clone(), WorldKind::Planet(3));
        let b = 57 << 4; // алмазный блок
        assert!(wd.set(w + 5, 900, -3, b));
        assert_eq!(wd.get(5, 900, w - 3), b);
        assert_eq!(wd.get(5 - w, 900, 2 * w - 3), b);
        assert_eq!(wd.get(w + 5, 900, -3), b);
        assert!(wd.set(5 - 3 * w, 900, w - 3, AIR_B));
        assert_eq!(wd.get(w + 5, 900, -3), AIR_B);
        assert!(wd.set(w + 5, 900, -3, b));
        assert_eq!(wd.save(), 1);
        let files: Vec<String> = std::fs::read_dir(&dir).unwrap().flatten().map(|e| e.file_name().to_string_lossy().to_string()).filter(|n| n.ends_with(".bin")).collect();
        let n = w / 16;
        assert_eq!(files, vec![format!("c.0.{}.{}.bin", 900 >> 4, n - 1)]);
        // перечитанный мир видит блок с любой стороны шва
        let again = World::new(dir.clone(), WorldKind::Planet(3));
        assert_eq!(again.get(-w + 5, 900, -3), b);
        let _ = std::fs::remove_dir_all(&dir);
    }
    const AIR_B: u16 = 0;

    #[test]
    fn resync_keeps_visible_images_right() {
        // ревью: корабль стоит на x = 10, зритель облетел мир и вернулся на W + 10 — образ надо переслать
        let wid = planet_wid(0);
        let w = get(0).w as f64;
        assert!(resync_due(wid, (10.0, 0.0), (w + 10.0, 0.0)));
        assert!(image_moved(wid, (10.0, 0.0), (w + 10.0, 0.0), (10.0, 0.0)));
        assert_eq!(near(wid, w + 10.0, 10.0), w + 10.0);
        // мелкий шаг — без пересылки; незамкнутые миры — никогда
        assert!(!resync_due(wid, (10.0, 0.0), (10.0 + RESYNC - 1.0, -RESYNC + 1.0)));
        assert!(!resync_due(1, (0.0, 0.0), (1e6, 1e6)));
        assert!(!image_moved(1, (0.0, 0.0), (1e6, 1e6), (5.0, 5.0)));
        let _ = (resync_due(wid, (f64::NAN, 0.0), (0.0, f64::INFINITY)), image_moved(wid, (f64::NAN, 0.0), (0.0, 1e300), (1.0, -1e300)));
        // между пересылками (зритель ближе RESYNC к месту рассылки) всё в пределах наибольшей дальности 1040
        // (+ запас) показано в своём ближайшем образе — у каждой планеты
        let mut seed = 12345u64;
        let mut rnd = |a: f64| {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            (seed >> 11) as f64 / (1u64 << 53) as f64 * a
        };
        for r in 0..crate::planet_world::all().len() {
            let wid = planet_wid(r);
            let w = get(r).w as f64;
            assert!(w / 2.0 - RESYNC > 1040.0 + 64.0, "W = {w}");
            for _ in 0..20000 {
                let s = rnd(10.0 * w) - 5.0 * w;
                let v = s + rnd(2.0 * RESYNC) - RESYNC;
                if (v - s).abs() >= RESYNC {
                    continue;
                }
                let o = v + rnd(2.0 * 1104.0) - 1104.0 + (rnd(8.0).floor() - 4.0) * w; // любой образ точки рядом с зрителем
                assert_eq!(near(wid, s, o), near(wid, v, o), "s {s} v {v} o {o}");
            }
        }
    }

    #[test]
    fn canon_delta_near_edges_and_negatives() {
        let wid = planet_wid(2);
        let w = get(2).w;
        let wf = w as f64;
        assert_eq!(period(wid), Some(w));
        // canon
        assert_eq!(canon_i(wid, -1), w - 1);
        assert_eq!(canon_i(wid, w), 0);
        assert_eq!(canon_i(wid, 2 * w + 3), 3);
        assert_eq!(canon_i(wid, -3 * w), 0);
        assert_eq!(canon(wid, -0.25), wf - 0.25);
        assert_eq!(canon(wid, wf), 0.0);
        assert!((0.0..wf).contains(&canon(wid, -1e-18)));
        assert_eq!(canon(wid, 5.0 * wf + 1.5), 1.5);
        assert_eq!(canon_key((wid, -1, 70, w + 1)), (wid, w - 1, 70, 1));
        // delta: кратчайшая разность
        assert_eq!(delta(wid, 1.0, wf - 1.0), 2.0);
        assert_eq!(delta(wid, wf - 1.0, 1.0), -2.0);
        assert_eq!(delta(wid, 10.0, 10.0 + 7.0 * wf), 0.0);
        assert_eq!(delta(wid, -wf / 2.0, 0.0), -wf / 2.0); // ровно половина — в [−W/2, W/2)
        assert_eq!(delta(wid, wf / 2.0, 0.0), -wf / 2.0);
        for a in [-3.0 * wf - 0.5, -1.0, 0.0, 0.5, wf - 0.5, wf, 2.0 * wf + 17.0] {
            for b in [-wf, -0.5, 0.0, 3.0, wf / 2.0, wf + 2.0, 9.0 * wf] {
                let d = delta(wid, a, b);
                assert!((-wf / 2.0..wf / 2.0).contains(&d), "{a} {b} {d}");
                assert_eq!(((a - b - d) / wf).fract(), 0.0);
            }
        }
        // near: образ около зрителя
        assert_eq!(near(wid, wf + 3.0, 1.0), wf + 1.0);
        assert_eq!(near(wid, -2.0, wf - 1.0), -1.0);
        assert_eq!(near(wid, 1.0, 1.0), 1.0);
        assert_eq!(near(wid, 1.0, -wf - 2.0), -2.0);
        assert_eq!(near_i(wid, wf + 0.5, 1), w + 1);
        assert_eq!(near_i(wid, 2.0, w + 1), 1);
        assert_eq!(near_i(wid, -3.0, w - 2), -2);
        assert_eq!(shift_i(wid, 0.0, wf - 2.0), -w);
        // столбцы
        let n = w >> 4;
        assert_eq!(near_chunk(wid, 0, n - 1), -1);
        assert_eq!(near_chunk(wid, n, 1), n + 1);
        assert_eq!(near_chunk(wid, -1, n + 2), 2);
        assert_eq!(near_chunk(wid, 3, 3), 3);
        // мусор от клиента — без паники
        let _ = (near(wid, f64::NAN, 1.0), near_i(wid, 1e300, 5), shift_i(wid, -1e300, 1e300), canon(wid, f64::INFINITY));
        let _ = near_chunk(wid, i32::MAX, i32::MIN);
    }
}
