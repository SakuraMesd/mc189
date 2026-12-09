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
